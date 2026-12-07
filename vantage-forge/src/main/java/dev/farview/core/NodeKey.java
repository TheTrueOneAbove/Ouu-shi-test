package dev.farview.core;

/**
 * Packs (level, x, z) of a LOD node into one long. A level-L node covers 32 columns per side, each column
 * 2^L blocks wide, so it spans {@code 32 << L} blocks.
 */
public final class NodeKey {
	public static final int MAX_LEVEL = 8;

	private NodeKey() {}

	public static long of(int level, int x, int z) {
		return ((long) level << 60) | ((long) (x & 0x3FFFFFFF) << 30) | (z & 0x3FFFFFFFL);
	}

	public static int level(long k) { return (int) (k >>> 60); }
	public static int x(long k) { return (int) ((k << 4) >> 34); }
	public static int z(long k) { return (int) ((k << 34) >> 34); }

	/** Width in blocks of a node at this level. */
	public static int span(int level) { return 32 << level; }

	public static long parent(long k) {
		return of(level(k) + 1, x(k) >> 1, z(k) >> 1);
	}

	public static long child(long k, int i) {
		return of(level(k) - 1, (x(k) << 1) | (i & 1), (z(k) << 1) | (i >> 1));
	}

	public static long neighbor(long k, int dx, int dz) {
		return of(level(k), x(k) + dx, z(k) + dz);
	}

	public static String str(long k) {
		return "L" + level(k) + "[" + x(k) + "," + z(k) + "]";
	}
}
