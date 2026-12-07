package dev.farview.core;

import java.util.Arrays;

/** Column-level operations: downsampling 2x2 columns into one and keeping segment counts bounded. */
public final class Columns {
	private Columns() {}

	private static final ThreadLocal<long[]> SCRATCH = ThreadLocal.withInitial(() -> new long[256]);
	private static final ThreadLocal<long[]> OUT = ThreadLocal.withInitial(() -> new long[256]);

	/**
	 * Layers stored per column. Storage always keeps full detail; the vertical quality setting is applied when
	 * meshing (see {@link NodeData#limited}), so changing it takes effect without regenerating anything.
	 */
	public static final int STORE_SEGMENTS = 32;

	public static int stored(int level) {
		return maxSegments(level, STORE_SEGMENTS);
	}

	/** Max segments kept per column at a given level. Coarser levels keep fewer. */
	public static int maxSegments(int level, int base) {
		return Math.max(2, base - level * 2);
	}

	/**
	 * Merge up to four child columns (one level finer) into one column. Solid material wins over water,
	 * the highest surface supplies the cap colour, and small vertical gaps are closed at coarse levels.
	 */
	public static long[] downsample(long[] a, long[] b, long[] c, long[] d, int level, int maxSegs) {
		long[] tmp = SCRATCH.get();
		int n = 0;
		for (long[] col : new long[][]{a, b, c, d}) {
			if (col == null) continue;
			if (n + col.length > tmp.length) {
				tmp = Arrays.copyOf(tmp, (n + col.length) * 2);
				SCRATCH.set(tmp);
			}
			System.arraycopy(col, 0, tmp, n, col.length);
			n += col.length;
		}
		if (n == 0) return new long[0];
		sortByTopDesc(tmp, n);

		int gap = level <= 1 ? 1 : Math.min(1 << (level - 1), 16);
		long[] out = OUT.get();
		if (out.length < n * 2 + 4) {
			out = new long[n * 2 + 4];
			OUT.set(out);
		}
		int on = 0;

		// Pass 1: union of solid (non-fluid) intervals, one linear sweep over the top-down sorted input.
		boolean open = false;
		long topSeg = 0, body = 0;
		int top = 0, bottom = 0, sky = 0, blk = 0;
		for (int i = 0; i < n; i++) {
			long t = tmp[i];
			if (isFluid(t)) continue;
			if (open && Seg.top(t) >= bottom - gap) {
				bottom = Math.min(bottom, Seg.bottom(t));
				sky = Math.max(sky, Seg.sky(t));
				blk = Math.max(blk, Seg.block(t));
				if (body == 0 && !Seg.cap(t)) body = t;
				continue;
			}
			if (open) on = emitSolid(out, on, topSeg, body, top, bottom, sky, blk);
			open = true;
			topSeg = t;
			body = Seg.cap(t) ? 0 : t;
			top = Seg.top(t);
			bottom = Seg.bottom(t);
			sky = Seg.sky(t);
			blk = Seg.block(t);
		}
		if (open) on = emitSolid(out, on, topSeg, body, top, bottom, sky, blk);
		int solidCount = on;

		// Pass 2: fluid intervals, minus whatever is already solid.
		open = false;
		long fluid = 0;
		for (int i = 0; i < n; i++) {
			long t = tmp[i];
			if (!isFluid(t)) continue;
			if (open && Seg.top(t) >= bottom - 1) {
				bottom = Math.min(bottom, Seg.bottom(t));
				continue;
			}
			if (open) on = subtractAndAppend(fluid, top, bottom, out, solidCount, on);
			open = true;
			fluid = Seg.withCap(t, false);
			top = Seg.top(t);
			bottom = Seg.bottom(t);
		}
		if (open) on = subtractAndAppend(fluid, top, bottom, out, solidCount, on);

		sortByTopDesc(out, on);
		return limit(Arrays.copyOf(out, on), maxSegs);
	}

	private static int emitSolid(long[] out, int on, long topSeg, long body, int top, int bottom, int sky, int blk) {
		if (body != 0 && (Seg.rgb(body) != Seg.rgb(topSeg) || Seg.tex(body) != Seg.tex(topSeg)) && top > bottom) {
			out[on++] = Seg.withLight(Seg.withCap(Seg.withRange(topSeg, top, top), true), sky, blk);
			out[on++] = Seg.withLight(Seg.withCap(Seg.withRange(body, top - 1, bottom), false), sky, blk);
		} else {
			out[on++] = Seg.withLight(Seg.withRange(topSeg, top, bottom), sky, blk);
		}
		return on;
	}

	private static int subtractAndAppend(long seg, int top, int bottom, long[] out, int solidCount, int on) {
		// Solid intervals are disjoint; walk them and emit the fluid pieces that are not covered.
		int curTop = top;
		// Solid list is in descending order of top already (pass 1 walks sorted input).
		for (int k = 0; k < solidCount && curTop >= bottom; k++) {
			long s = out[k];
			int st = Seg.top(s), sb = Seg.bottom(s);
			if (sb > curTop) continue;
			if (st < bottom) break;
			if (st < curTop) {
				out[on++] = Seg.withRange(seg, curTop, Math.max(st + 1, bottom));
			}
			curTop = Math.min(curTop, sb - 1);
		}
		if (curTop >= bottom) out[on++] = Seg.withRange(seg, curTop, bottom);
		return on;
	}

	static boolean isFluid(long s) {
		int m = Seg.mat(s);
		return m == Seg.MAT_WATER;
	}

	/**
	 * Reduce a top-down sorted column to at most maxSegs segments by filling the smallest gaps. A surface
	 * cap (grass, sand, snow) is merged into its body last, and then keeps its colour, so distant terrain
	 * keeps the colour you would see from above.
	 */
	public static long[] limit(long[] col, int maxSegs) {
		int n = col.length;
		if (n <= maxSegs) return col;
		long[] c = col.clone();
		while (n > maxSegs) {
			int best = 0;
			long bestScore = Long.MAX_VALUE;
			for (int i = 0; i + 1 < n; i++) {
				long score = (long) Seg.bottom(c[i]) - Seg.top(c[i + 1]);
				if (Seg.cap(c[i])) score += 1L << 32;
				// Keep water separate from what is under it as long as possible: it is drawn see-through.
				if ((Seg.mat(c[i]) == Seg.MAT_WATER) != (Seg.mat(c[i + 1]) == Seg.MAT_WATER)) score += 1L << 33;
				if (score < bestScore) { bestScore = score; best = i; }
			}
			long up = c[best], lo = c[best + 1];
			long keep = Seg.cap(up) ? up : (Seg.height(up) >= Seg.height(lo) ? up : lo);
			long merged = Seg.withRange(keep, Seg.top(up), Seg.bottom(lo));
			merged = Seg.withLight(merged, Math.max(Seg.sky(up), Seg.sky(lo)), Math.max(Seg.block(up), Seg.block(lo)));
			c[best] = Seg.withCap(merged, false);
			System.arraycopy(c, best + 2, c, best + 1, n - best - 2);
			n--;
		}
		return Arrays.copyOf(c, n);
	}

	static void sortByTopDesc(long[] a, int n) {
		// Insertion sort: columns are tiny (usually < 16 segments).
		for (int i = 1; i < n; i++) {
			long v = a[i];
			int t = Seg.top(v);
			int j = i - 1;
			while (j >= 0 && Seg.top(a[j]) < t) {
				a[j + 1] = a[j];
				j--;
			}
			a[j + 1] = v;
		}
	}
}
