package dev.farview.core;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;

/**
 * Immutable 32x32 grid of columns. Replaced wholesale (copy-on-write) whenever it changes, so
 * mesher threads can read it without locking.
 */
public final class NodeData {
	public static final int SIZE = 32;
	public static final int COLUMNS = SIZE * SIZE;

	/** Column has data (generated or real). */
	public static final byte KNOWN = 1;
	/** Column data came from a real, loaded chunk (never overwritten by the generator). */
	public static final byte REAL = 2;
	/**
	 * Column made by the current generator. Generated columns without it (older trees and lighting) are made again.
	 * shortcut: one bit = one generator version, when the generator's output changes again, move to a new bit.
	 */
	public static final byte GEN = 8; // 4 was 0.2.x (guessed trees)

	private static final long[] NO_SEGS = new long[0];
	public static final NodeData EMPTY = new NodeData(new int[COLUMNS + 1], NO_SEGS, new byte[COLUMNS]);

	/** offsets[i]..offsets[i+1] is the segment range of column i (i = z * 32 + x). */
	final int[] offsets;
	final long[] segs;
	final byte[] flags;
	public final int minY;
	public final int maxY;
	public final int knownCount;
	public final int realCount;
	/** Most segments in any one column. */
	public final int maxColumnSegments;
	// Cached reduced copy for the last vertical-quality limit asked for (immutable, so safe to share).
	private record Limited(int maxSegs, NodeData view) {}
	private volatile Limited limited; // one field, so view and key are always read together

	/** Approximate heap size, including the cached reduced copy. */
	public long bytes() {
		Limited l = limited;
		NodeData v = l == null ? null : l.view;
		return 96L + segs.length * 8L + offsets.length * 4L + flags.length + (v != null && v != this ? v.segs.length * 8L : 0);
	}

	NodeData(int[] offsets, long[] segs, byte[] flags) {
		this.offsets = offsets;
		this.segs = segs;
		this.flags = flags;
		int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
		for (long s : segs) {
			lo = Math.min(lo, Seg.bottom(s));
			hi = Math.max(hi, Seg.top(s));
		}
		this.minY = segs.length == 0 ? 0 : lo;
		this.maxY = segs.length == 0 ? 0 : hi;
		int known = 0, real = 0;
		for (byte f : flags) {
			if ((f & KNOWN) != 0) known++;
			if ((f & REAL) != 0) real++;
		}
		this.knownCount = known;
		this.realCount = real;
		int most = 0;
		for (int c = 0; c < COLUMNS; c++) most = Math.max(most, offsets[c + 1] - offsets[c]);
		this.maxColumnSegments = most;
	}

	/**
	 * This data with at most {@code maxSegs} layers per column (see {@link Columns#limit}). A heightmap
	 * (1 layer) still keeps surface water separate from the ground under it, so water stays see-through.
	 */
	public NodeData limited(int maxSegs) {
		if (maxColumnSegments <= maxSegs) return this;
		Limited l = limited;
		if (l != null && l.maxSegs == maxSegs) return l.view;
		Builder b = new Builder();
		for (int c = 0; c < COLUMNS; c++) {
			long[] col = column(c);
			int lim = maxSegs;
			if (lim < 2 && col.length >= 2 && Seg.mat(col[0]) == Seg.MAT_WATER) lim = 2;
			b.set(c, Columns.limit(col, lim), flags[c]);
		}
		NodeData v = b.build();
		limited = new Limited(maxSegs, v);
		return v;
	}

	public static int idx(int x, int z) {
		return (z << 5) | x;
	}

	public int start(int col) { return offsets[col]; }
	public int end(int col) { return offsets[col + 1]; }
	public long seg(int i) { return segs[i]; }
	public byte flags(int col) { return flags[col]; }
	public boolean known(int col) { return (flags[col] & KNOWN) != 0; }
	public boolean real(int col) { return (flags[col] & REAL) != 0; }
	public boolean fullyKnown() { return knownCount == COLUMNS; }
	public int segmentCount() { return segs.length; }

	public long[] column(int col) {
		return Arrays.copyOfRange(segs, offsets[col], offsets[col + 1]);
	}

	/** Highest top y in the column, or Integer.MIN_VALUE if empty. */
	public int columnTop(int col) {
		int s = offsets[col];
		return s == offsets[col + 1] ? Integer.MIN_VALUE : Seg.top(segs[s]);
	}

	public Builder edit() {
		Builder b = new Builder();
		for (int c = 0; c < COLUMNS; c++) {
			int s = offsets[c], e = offsets[c + 1];
			b.cols[c] = s == e ? NO_SEGS : Arrays.copyOfRange(segs, s, e);
			b.flags[c] = flags[c];
		}
		return b;
	}

	public void write(DataOutputStream out) throws IOException {
		out.write(flags);
		for (int c = 0; c < COLUMNS; c++) {
			int n = offsets[c + 1] - offsets[c];
			out.writeByte(n);
		}
		for (long s : segs) out.writeLong(s);
	}

	public static NodeData read(DataInputStream in) throws IOException {
		byte[] flags = new byte[COLUMNS];
		in.readFully(flags);
		int[] offsets = new int[COLUMNS + 1];
		for (int c = 0; c < COLUMNS; c++) {
			offsets[c + 1] = offsets[c] + (in.readByte() & 0xFF);
		}
		long[] segs = new long[offsets[COLUMNS]];
		for (int i = 0; i < segs.length; i++) segs[i] = in.readLong();
		return new NodeData(offsets, segs, flags);
	}

	public static final class Builder {
		final long[][] cols = new long[COLUMNS][];
		final byte[] flags = new byte[COLUMNS];

		public Builder() {
			Arrays.fill(cols, NO_SEGS);
		}

		public void set(int col, long[] segs, byte flag) {
			cols[col] = segs == null ? NO_SEGS : segs;
			flags[col] = flag;
		}

		public long[] get(int col) { return cols[col]; }
		public byte flags(int col) { return flags[col]; }

		public NodeData build() {
			int[] offsets = new int[COLUMNS + 1];
			int total = 0;
			for (int c = 0; c < COLUMNS; c++) {
				int n = Math.min(cols[c].length, 255);
				offsets[c] = total;
				total += n;
			}
			offsets[COLUMNS] = total;
			long[] segs = new long[total];
			for (int c = 0; c < COLUMNS; c++) {
				System.arraycopy(cols[c], 0, segs, offsets[c], offsets[c + 1] - offsets[c]);
			}
			return new NodeData(offsets, segs, flags.clone());
		}
	}
}
