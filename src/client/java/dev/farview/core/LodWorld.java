package dev.farview.core;

import dev.farview.FarView;
import dev.farview.color.BlockColors;
import dev.farview.config.FarViewConfig;
import dev.farview.gen.FastGenerator;
import dev.farview.ingest.ChunkIngestor;
import dev.farview.ingest.ChunkSnapshot;
import dev.farview.mesh.LodMesher;
import dev.farview.mesh.Mesh;
import dev.farview.storage.LodStorage;
import dev.farview.work.Workers;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** All LOD state for one dimension: nodes in memory, their storage, generation, ingestion and meshing. */
public final class LodWorld {
	public final String name;
	public final int worldMinY;
	private final LodStorage storage;
	private final FastGenerator generator;
	private final Workers workers;
	private final ConcurrentHashMap<Long, LodNode> nodes = new ConcurrentHashMap<>();
	/** Nodes whose new mesh is ready for upload. */
	public final ConcurrentLinkedQueue<LodNode> meshReady = new ConcurrentLinkedQueue<>();
	/** Nodes dropped from memory; the renderer frees their GPU space. */
	public final ConcurrentLinkedQueue<LodNode> evicted = new ConcurrentLinkedQueue<>();

	private volatile double camX, camZ;
	private volatile int originX, originZ, originId;
	private long lastMaintenance;
	private volatile boolean closed;

	/** Bumped whenever node data or meshes change, so the renderer knows to re-select. */
	public final AtomicLong epoch = new AtomicLong();
	public final AtomicLong generatedNodes = new AtomicLong();
	public final AtomicLong ingestedChunks = new AtomicLong();
	public final AtomicLong meshedNodes = new AtomicLong();
	public final AtomicLong genNanos = new AtomicLong();
	public final AtomicInteger pendingIngest = new AtomicInteger();

	public LodWorld(String name, int worldMinY, LodStorage storage, FastGenerator generator, Workers workers) {
		this.name = name;
		this.worldMinY = worldMinY;
		this.storage = storage;
		this.generator = generator;
		this.workers = workers;
	}

	public boolean hasGenerator() { return generator != null; }
	public int nodeCount() { return nodes.size(); }
	public LodStorage storage() { return storage; }
	public Iterable<LodNode> nodes() { return nodes.values(); }

	public LodNode node(long key) {
		return nodes.computeIfAbsent(key, LodNode::new);
	}

	public LodNode peek(long key) {
		return nodes.get(key);
	}

	public void setCamera(double x, double z) {
		camX = x;
		camZ = z;
	}

	/** Called by the renderer when it moves the render origin. Remeshes everything it still needs. */
	public void setOrigin(int ox, int oz, int id) {
		originX = ox;
		originZ = oz;
		originId = id;
	}

	public int originId() { return originId; }

	// ------------------------------------------------------------------------------------------------
	// Requests from the renderer
	// ------------------------------------------------------------------------------------------------

	/** Make sure the node gets loaded/generated and meshed. Cheap when already in progress or done. */
	public void request(LodNode n, double priority) {
		n.lastTouched = System.currentTimeMillis();
		if (n.state.get() == LodNode.NONE && System.currentTimeMillis() < n.retryAfter) return;
		if (n.state.get() == LodNode.NONE && n.state.compareAndSet(LodNode.NONE, LodNode.LOADING)) {
			workers.submit(priority, () -> load(n));
		} else if (n.state.get() == LodNode.READY && n.data != null && n.pendingMesh == null
			&& n.gpuOriginStale(originId) && System.currentTimeMillis() >= n.retryAfter
			&& n.meshQueued.compareAndSet(false, true)) {
			workers.submit(priority + 0.5, () -> mesh(n));
		}
	}

	private void load(LodNode n) {
		if (closed) return;
		// The camera moved on and the node was evicted while queued: don't generate data nobody will see.
		if (n.removed) return;
		// Queued before a teleport / fast flight and not wanted since: give the worker to nodes the camera needs now.
		// Back to NONE + epoch bump, so the next selection asks again if it still wants it.
		if (n.data == null && System.currentTimeMillis() - n.lastTouched > 5_000) {
			n.state.set(LodNode.NONE);
			epoch.incrementAndGet();
			return;
		}
		try {
			load0(n);
		} catch (Throwable e) {
			// Never leave a node stuck in LOADING: treat it as empty so the renderer does not wait on it forever.
			FarView.LOG.warn("LOD load failed for {}", NodeKey.str(n.key), e);
			synchronized (n) {
				if (n.data == null) n.data = NodeData.EMPTY;
			}
			n.state.set(LodNode.READY);
		}
	}

	/** Saved data; with a generator, minus the columns an older generator made, so they are made again (real chunks stay). */
	private NodeData readDisk(long key) {
		NodeData d = storage.read(key);
		return d != null && generator != null && FarView.config().generator ? dropStale(d) : d;
	}

	/** Saved data without the columns an older generator made. */
	static NodeData dropStale(NodeData d) {
		boolean stale = false;
		for (int c = 0; c < NodeData.COLUMNS && !stale; c++) stale = d.known(c) && !d.real(c) && (d.flags(c) & NodeData.GEN) == 0;
		if (!stale) return d;
		NodeData.Builder b = NodeData.EMPTY.edit();
		for (int c = 0; c < NodeData.COLUMNS; c++) {
			if (d.known(c) && (d.real(c) || (d.flags(c) & NodeData.GEN) != 0)) b.set(c, d.column(c), d.flags(c));
		}
		return b.build();
	}

	private void load0(LodNode n) {
		long t0 = System.nanoTime();
		NodeData disk = null;
		if (n.data == null) disk = readDisk(n.key);
		synchronized (n) {
			if (n.data == null) n.data = disk != null ? disk : NodeData.EMPTY;
			else if (disk != null) n.data = mergeKeepReal(n.data, disk);
		}
		FarViewConfig cfg = FarView.config();
		BlockColors.Table table = BlockColors.table();
		// Low on heap: show what is saved, but generate the rest later (the renderer asks again).
		boolean tight = generator != null && cfg.generator && !n.data.fullyKnown() && heapTight();
		if (tight) heapPauses.incrementAndGet();
		if (generator != null && cfg.generator && table != null && !n.data.fullyKnown() && !tight) {
			try {
				NodeData before = n.data;
				NodeData.Builder b = generator.generate(n.level, n.x, n.z, before, table, cfg.fakeTrees,
					Columns.stored(n.level), cfg.genStep(n.level));
				synchronized (n) {
					// Ingestion may have landed while we were generating: never overwrite real columns.
					NodeData cur = n.data;
					if (cur != before) {
						for (int c = 0; c < NodeData.COLUMNS; c++) {
							if (cur.known(c)) b.set(c, cur.column(c), cur.flags(c));
						}
					}
					n.data = b.build();
					n.dirty = true;
				}
				generatedNodes.incrementAndGet();
				genNanos.addAndGet(System.nanoTime() - t0);
			} catch (Throwable e) {
				FarView.LOG.warn("LOD generation failed for {}", NodeKey.str(n.key), e);
			}
		}
		n.version.incrementAndGet();
		n.state.set(LodNode.READY);
		epoch.incrementAndGet();
		queueMesh(n, 0);
		remeshNeighbors(n);
		if (tight) {
			n.retryAfter = System.currentTimeMillis() + 1500;
			n.state.set(LodNode.NONE);
		}
	}

	private static NodeData mergeKeepReal(NodeData cur, NodeData disk) {
		NodeData.Builder b = disk.edit();
		for (int c = 0; c < NodeData.COLUMNS; c++) {
			if (cur.real(c) || (cur.known(c) && !disk.known(c))) b.set(c, cur.column(c), cur.flags(c));
		}
		return b.build();
	}

	private void ensureLoaded(LodNode n) {
		if (n.data != null) return;
		NodeData disk = readDisk(n.key);
		synchronized (n) {
			if (n.data == null) n.data = disk != null ? disk : NodeData.EMPTY;
		}
	}

	// ------------------------------------------------------------------------------------------------
	// Ingestion of real chunks
	// ------------------------------------------------------------------------------------------------

	public void ingest(ChunkSnapshot snap) {
		pendingIngest.incrementAndGet();
		double dx = (snap.chunkX << 4) - camX, dz = (snap.chunkZ << 4) - camZ;
		// Ahead of generation: each queued snapshot holds a whole chunk in RAM.
		workers.submit(-0.5 + Math.min(0.4, Math.sqrt(dx * dx + dz * dz) / 65536.0), () -> {
			try {
				doIngest(snap);
			} finally {
				pendingIngest.decrementAndGet();
			}
		});
	}

	private void doIngest(ChunkSnapshot snap) {
		if (closed) return;
		BlockColors.Table table = BlockColors.table();
		if (table == null) return;
		FarViewConfig cfg = FarView.config();
		long[][] cols = ChunkIngestor.voxelize(snap, table, cfg.caveCulling, Columns.stored(0));

		LodNode n = node(NodeKey.of(0, snap.chunkX >> 1, snap.chunkZ >> 1));
		ensureLoaded(n);
		int ox = (snap.chunkX & 1) << 4, oz = (snap.chunkZ & 1) << 4;
		synchronized (n) {
			// The server resends chunks every time you walk back: unchanged data must not remesh this node, its
			// neighbours and every coarser level again (that churn kept the CPU busy and the phone throttling).
			if (same(n.data, cols, ox, oz)) return;
			NodeData.Builder b = n.data.edit();
			for (int z = 0; z < 16; z++) {
				for (int x = 0; x < 16; x++) {
					b.set(NodeData.idx(ox + x, oz + z), cols[(z << 4) | x], (byte) (NodeData.KNOWN | NodeData.REAL));
				}
			}
			n.data = b.build();
			n.dirty = true;
		}
		n.version.incrementAndGet();
		ingestedChunks.incrementAndGet();
		afterChange(n);

		// Propagate the real data up through every coarser level.
		LodNode child = n;
		for (int lvl = 1; lvl <= NodeKey.MAX_LEVEL; lvl++) {
			LodNode parent = node(NodeKey.parent(child.key));
			ensureLoaded(parent);
			NodeData cd = child.data;
			int qx = (child.x & 1) << 4, qz = (child.z & 1) << 4;
			int maxSegs = Columns.stored(lvl);
			boolean changed = false;
			synchronized (parent) {
				NodeData pd = parent.data;
				NodeData.Builder b = pd.edit();
				for (int z = 0; z < 16; z++) {
					for (int x = 0; x < 16; x++) {
						int c00 = NodeData.idx(x * 2, z * 2), c10 = c00 + 1, c01 = c00 + 32, c11 = c00 + 33;
						byte f = (byte) (cd.flags(c00) | cd.flags(c10) | cd.flags(c01) | cd.flags(c11));
						if ((f & NodeData.REAL) == 0) continue;
						int pc = NodeData.idx(qx + x, qz + z);
						long[] merged = Columns.downsample(cd.column(c00), cd.column(c10), cd.column(c01), cd.column(c11), lvl, maxSegs);
						if ((pd.flags(pc) & NodeData.REAL) != 0 && java.util.Arrays.equals(merged, pd.column(pc))) continue;
						b.set(pc, merged, (byte) (NodeData.KNOWN | NodeData.REAL));
						changed = true;
					}
				}
				if (changed) {
					parent.data = b.build();
					parent.dirty = true;
				}
			}
			if (!changed) break;
			parent.version.incrementAndGet();
			afterChange(parent);
			child = parent;
		}
	}

	private static boolean same(NodeData d, long[][] cols, int ox, int oz) {
		for (int z = 0; z < 16; z++)
			for (int x = 0; x < 16; x++) {
				int c = NodeData.idx(ox + x, oz + z);
				if ((d.flags(c) & NodeData.REAL) == 0 || !java.util.Arrays.equals(d.column(c), cols[(z << 4) | x])) return false;
			}
		return true;
	}

	private void afterChange(LodNode n) {
		if (n.state.get() != LodNode.READY && n.state.compareAndSet(LodNode.NONE, LodNode.READY)) {
			// Created by ingestion: it is ready, but it may still need generation for its other columns.
			if (generator != null && FarView.config().generator && !n.data.fullyKnown()) {
				n.state.set(LodNode.LOADING);
				workers.submit(priorityOf(n), () -> load(n));
				return;
			}
		}
		if (n.gpuVersion >= 0 || n.pendingMesh != null || n.lastTouched > System.currentTimeMillis() - 5000) {
			queueMesh(n, priorityOf(n));
			remeshNeighbors(n);
		}
	}

	private double priorityOf(LodNode n) {
		double cx = n.minBlockX() + n.span() / 2.0 - camX, cz = n.minBlockZ() + n.span() / 2.0 - camZ;
		return Math.sqrt(cx * cx + cz * cz) / n.span();
	}

	// ------------------------------------------------------------------------------------------------
	// Meshing
	// ------------------------------------------------------------------------------------------------

	private void queueMesh(LodNode n, double priority) {
		if (n.meshQueued.compareAndSet(false, true)) workers.submit(priority + 0.25, () -> mesh(n));
	}

	private void remeshNeighbors(LodNode n) {
		for (int[] d : new int[][]{{0, -1}, {0, 1}, {-1, 0}, {1, 0}}) {
			LodNode o = nodes.get(NodeKey.neighbor(n.key, d[0], d[1]));
			if (o != null && o.state.get() == LodNode.READY && (o.gpuVersion >= 0 || o.pendingMesh != null)) {
				queueMesh(o, priorityOf(o) + 1);
			}
		}
	}

	/** Most native memory unuploaded meshes may hold before meshing waits for the renderer to catch up. */
	private static final long MESH_BACKLOG = 32L << 20;

	private void mesh(LodNode n) {
		// Back-pressure: wait (bounded) while the renderer has a large backlog of meshes to upload.
		for (int i = 0; i < 200 && Mesh.LIVE_BYTES.get() > MESH_BACKLOG && !closed; i++) {
			try { Thread.sleep(5); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
		}
		n.meshQueued.set(false);
		if (closed || n.removed) return;
		NodeData d = n.data;
		if (d == null) return;
		int version = n.version.get();
		// Vertical quality is applied here, at mesh time, on the full-detail stored data.
		int segs = FarView.config().rVertical.segments(n.level);
		d = d.limited(segs);
		NodeData[] nb = new NodeData[4];
		int[][] dirs = {{0, -1}, {0, 1}, {-1, 0}, {1, 0}};
		for (int i = 0; i < 4; i++) {
			LodNode o = nodes.get(NodeKey.neighbor(n.key, dirs[i][0], dirs[i][1]));
			NodeData od = o == null ? null : o.data;
			nb[i] = od == null ? null : od.limited(segs);
		}
		int oid = originId;
		Mesh m = LodMesher.build(d, nb, n.level, n.x, n.z, originX, originZ, worldMinY, version, oid);
		if (closed) {
			// The world closed while meshing: nobody will upload or free this.
			m.free();
			return;
		}
		Mesh old;
		synchronized (n) {
			old = n.pendingMesh;
			n.pendingMesh = m;
		}
		if (old != null) old.free();
		if (closed) {
			// Closed while we stored it: close() may already have swept this node.
			freePending(n);
			return;
		}
		meshedNodes.incrementAndGet();
		meshReady.add(n);
		epoch.incrementAndGet();
	}

	/** Re-mesh every loaded node (used after the render origin moves). */
	public void remeshAll() {
		for (LodNode n : nodes.values()) {
			if (n.state.get() == LodNode.READY) queueMesh(n, priorityOf(n) + 2);
		}
	}

	/** Drop data and meshes so everything is regenerated / re-meshed from storage. */
	public void invalidateMeshes() {
		remeshAll();
	}

	// ------------------------------------------------------------------------------------------------
	// Maintenance
	// ------------------------------------------------------------------------------------------------

	/** Periodic: save dirty nodes, unload far ones. Called from the client thread. */

	public void maintain(int lodRadius, double detailDistance, double growth) {
		long now = System.currentTimeMillis();
		if (now - lastMaintenance < 2000 || !maintaining.compareAndSet(false, true)) return;
		lastMaintenance = now;
		// The scan walks every node: keep it off the render thread.
		workers.submit(-1, () -> {
			try {
				maintain0(lodRadius, detailDistance, growth);
			} finally {
				maintaining.set(false);
			}
		});
	}

	private final java.util.concurrent.atomic.AtomicBoolean maintaining = new java.util.concurrent.atomic.AtomicBoolean();

	private void maintain0(int lodRadius, double detailDistance, double growth) {
		if (closed) return;
		long now = System.currentTimeMillis();
		List<LodNode> drop = new ArrayList<>(), spare = new ArrayList<>();
		long budget = FarView.config().rMaxCpuBytes, used = 0;
		if (heapTight()) budget /= 2;
		for (LodNode n : nodes.values()) {
			if (n.dirty) {
				n.dirty = false;
				NodeData d = n.data;
				if (d != null) storage.write(n.key, d);
			}
			double half = n.span() / 2.0;
			double dx = Math.max(0, Math.abs(n.minBlockX() + half - camX) - half);
			double dz = Math.max(0, Math.abs(n.minBlockZ() + half - camZ) - half);
			double dist = Math.sqrt(dx * dx + dz * dz);
			double keep = Math.min(lodRadius + 512.0, detailDistance * 2.0 * Math.pow(growth, n.level)) + n.span() * 2.0;
			boolean idle = n.state.get() != LodNode.LOADING && !n.meshQueued.get();
			if (dist > keep && now - n.lastTouched > 10_000 && idle) {
				droppedFar.incrementAndGet();
				drop.add(n);
				continue;
			}
			NodeData d = n.data;
			if (d != null) used += d.bytes();
			if (now - n.lastTouched > 3_000 && idle) spare.add(n);
		}
		// Hard memory cap: past it, drop the farthest nodes not used in the last few seconds (they stay on disk).
		if (used > budget) {
			spare.sort((a, b) -> Double.compare(camDist(b), camDist(a)));
			for (LodNode n : spare) {
				if (used <= budget * 0.9) break;
				NodeData d = n.data;
				if (d != null) used -= d.bytes();
				droppedCap.incrementAndGet();
				drop.add(n);
			}
		}
		dataBytes = used;
		for (LodNode n : drop) {
			if (n.dirty && n.data != null) storage.write(n.key, n.data);
			nodes.remove(n.key);
			n.removed = true;
			evicted.add(n);
		}
		storage.flush();
		if (!drop.isEmpty()) epoch.incrementAndGet();
	}

	/** Since the last memory report: generation skipped for low heap, nodes dropped by distance / by the RAM cap. */
	public final AtomicInteger heapPauses = new AtomicInteger(), droppedFar = new AtomicInteger(), droppedCap = new AtomicInteger();
	/** LOD data held in memory at the last maintenance pass. */
	public volatile long dataBytes;

	public int storagePending() { return storage.pendingCount(); }

	/** True when over 80% of the Java heap was still live after the last garbage collection. */
	public static boolean heapTight() {
		long max = Runtime.getRuntime().maxMemory();
		try {
			long live = 0;
			for (var p : java.lang.management.ManagementFactory.getMemoryPoolMXBeans()) {
				if (p.getType() != java.lang.management.MemoryType.HEAP) continue;
				var u = p.getCollectionUsage();
				if (u != null) live += u.getUsed();
			}
			return live > max * 0.8;
		} catch (Throwable t) {
			Runtime r = Runtime.getRuntime();
			return r.totalMemory() - r.freeMemory() > max * 0.9;
		}
	}

	private double camDist(LodNode n) {
		double half = n.span() / 2.0;
		double dx = Math.max(0, Math.abs(n.minBlockX() + half - camX) - half);
		double dz = Math.max(0, Math.abs(n.minBlockZ() + half - camZ) - half);
		return Math.sqrt(dx * dx + dz * dz);
	}

	public void close() {
		closed = true;
		for (LodNode n : nodes.values()) {
			if (n.dirty && n.data != null) storage.write(n.key, n.data);
			n.removed = true;
			freePending(n);
		}
		// Nodes already evicted from the map can still hold a mesh in these queues.
		for (LodNode n; (n = meshReady.poll()) != null; ) freePending(n);
		for (LodNode n; (n = evicted.poll()) != null; ) freePending(n);
		storage.flush();
	}

	private static void freePending(LodNode n) {
		Mesh m;
		synchronized (n) {
			m = n.pendingMesh;
			n.pendingMesh = null;
		}
		if (m != null) m.free();
	}

	public void purge() {
		// workers.clear() may drop a queued maintain/ingest task whose finally would reset these.
		maintaining.set(false);
		pendingIngest.set(0);
		for (LodNode n : nodes.values()) {
			n.removed = true;
			evicted.add(n);
		}
		nodes.clear();
		storage.purge();
	}
}
