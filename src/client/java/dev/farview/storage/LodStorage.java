package dev.farview.storage;

import dev.farview.FarView;
import dev.farview.core.NodeData;
import dev.farview.core.NodeKey;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * Region files: 8x8 nodes of one level per file. Layout: magic, version, 64 x (offset, length), blobs.
 * Writes are batched per region and done atomically (temp file + move), so a crash never corrupts a region.
 */
public final class LodStorage {
	private static final int MAGIC = 0x46565231; // "FVR1"
	/** 3: block texture ids in segments (6-bit colour). 2: water texture colour, sea-floor light, full detail. */
	private static final int VERSION = 3;
	private static final int REGION = 8;
	private static final int ENTRIES = REGION * REGION;
	private static final int HEADER = 8 + ENTRIES * 8;

	private final Path root;
	private final Map<String, Object> locks = new ConcurrentHashMap<>();
	private final Map<Long, NodeData> pending = new ConcurrentHashMap<>();

	public LodStorage(Path root) {
		this.root = root;
	}

	public Path root() { return root; }

	private Path regionFile(int level, int rx, int rz) {
		return root.resolve("L" + level).resolve(rx + "." + rz + ".fvr");
	}

	private Object lock(Path p) {
		return locks.computeIfAbsent(p.toString(), k -> new Object());
	}

	private static int entry(long key) {
		return (Math.floorMod(NodeKey.z(key), REGION) * REGION) + Math.floorMod(NodeKey.x(key), REGION);
	}

	public NodeData read(long key) {
		NodeData p = pending.get(key);
		if (p != null) return p;
		Path file = regionFile(NodeKey.level(key), Math.floorDiv(NodeKey.x(key), REGION), Math.floorDiv(NodeKey.z(key), REGION));
		if (!Files.exists(file)) return null;
		synchronized (lock(file)) {
			try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
				if (raf.length() < HEADER || raf.readInt() != MAGIC || raf.readInt() != VERSION) return null;
				raf.seek(8 + entry(key) * 8L);
				int off = raf.readInt(), len = raf.readInt();
				if (len <= 0 || off < HEADER || off + (long) len > raf.length()) return null;
				byte[] blob = new byte[len];
				raf.seek(off);
				raf.readFully(blob);
				return decode(blob);
			} catch (Exception e) {
				FarView.LOG.warn("Failed reading LOD node {} from {}", NodeKey.str(key), file, e);
				return null;
			}
		}
	}

	/** Queue a node for saving; written on the next flush. */
	public void write(long key, NodeData data) {
		pending.put(key, data);
	}

	public int pendingCount() { return pending.size(); }

	/** Write all queued nodes, grouped by region. */
	public void flush() {
		if (pending.isEmpty()) return;
		Map<Path, Map<Integer, NodeData>> byRegion = new HashMap<>();
		Map<Long, NodeData> taken = new HashMap<>();
		for (Long key : pending.keySet().toArray(new Long[0])) {
			NodeData d = pending.get(key);
			if (d == null) continue;
			taken.put(key, d);
			Path file = regionFile(NodeKey.level(key), Math.floorDiv(NodeKey.x(key), REGION), Math.floorDiv(NodeKey.z(key), REGION));
			byRegion.computeIfAbsent(file, f -> new HashMap<>()).put(entry(key), d);
		}
		java.util.Set<Path> failed = new java.util.HashSet<>();
		for (Map.Entry<Path, Map<Integer, NodeData>> e : byRegion.entrySet()) {
			try {
				writeRegion(e.getKey(), e.getValue());
			} catch (Exception ex) {
				failed.add(e.getKey());
				FarView.LOG.warn("Failed writing LOD region {}", e.getKey(), ex);
			}
		}
		// Drop only entries that were written and not replaced by a newer write meanwhile; failed ones retry next flush.
		taken.forEach((key, d) -> {
			if (!failed.contains(regionFile(NodeKey.level(key), Math.floorDiv(NodeKey.x(key), REGION), Math.floorDiv(NodeKey.z(key), REGION))))
				pending.remove(key, d);
		});
	}

	private void writeRegion(Path file, Map<Integer, NodeData> updates) throws IOException {
		synchronized (lock(file)) {
			byte[][] blobs = new byte[ENTRIES][];
			if (Files.exists(file)) {
				try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
					if (raf.length() >= HEADER && raf.readInt() == MAGIC && raf.readInt() == VERSION) {
						int[] off = new int[ENTRIES], len = new int[ENTRIES];
						for (int i = 0; i < ENTRIES; i++) {
							off[i] = raf.readInt();
							len[i] = raf.readInt();
						}
						for (int i = 0; i < ENTRIES; i++) {
							if (updates.containsKey(i) || len[i] <= 0 || off[i] < HEADER || off[i] + (long) len[i] > raf.length()) continue;
							blobs[i] = new byte[len[i]];
							raf.seek(off[i]);
							raf.readFully(blobs[i]);
						}
					}
				}
			}
			for (Map.Entry<Integer, NodeData> u : updates.entrySet()) blobs[u.getKey()] = encode(u.getValue());

			Files.createDirectories(file.getParent());
			Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
			try (DataOutputStream out = new DataOutputStream(new java.io.BufferedOutputStream(Files.newOutputStream(tmp), 1 << 16))) {
				out.writeInt(MAGIC);
				out.writeInt(VERSION);
				int pos = HEADER;
				for (int i = 0; i < ENTRIES; i++) {
					int l = blobs[i] == null ? 0 : blobs[i].length;
					out.writeInt(l == 0 ? 0 : pos);
					out.writeInt(l);
					pos += l;
				}
				for (byte[] b : blobs) if (b != null) out.write(b);
			}
			try {
				Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (java.nio.file.AtomicMoveNotSupportedException e) {
				// Some phone storage can't rename atomically; a plain replace is still safe under the region lock.
				Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
			}
		}
	}

	private static byte[] encode(NodeData d) throws IOException {
		ByteArrayOutputStream bos = new ByteArrayOutputStream(4096);
		Deflater def = new Deflater(Deflater.BEST_SPEED);
		try (DataOutputStream out = new DataOutputStream(new DeflaterOutputStream(bos, def, 8192))) {
			d.write(out);
		} finally {
			def.end();
		}
		return bos.toByteArray();
	}

	private static NodeData decode(byte[] blob) throws IOException {
		Inflater inf = new Inflater();
		try (DataInputStream in = new DataInputStream(new InflaterInputStream(new ByteArrayInputStream(blob), inf, 8192))) {
			return NodeData.read(in);
		} finally {
			inf.end();
		}
	}

	/** Delete everything stored for this world/dimension. */
	public void purge() {
		pending.clear();
		try {
			if (!Files.exists(root)) return;
			try (var walk = Files.walk(root)) {
				walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
					try { Files.deleteIfExists(p); } catch (IOException ignored) {}
				});
			}
		} catch (IOException e) {
			FarView.LOG.warn("Failed to purge {}", root, e);
		}
	}
}
