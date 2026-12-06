package dev.farview.core;

/**
 * A column segment: a vertical run of "stuff" packed into one long.
 *
 * <pre>
 * bits  0-11  top y (inclusive)    stored as y + 2048
 * bits 12-23  bottom y (inclusive) stored as y + 2048
 * bits 24-47  RGB colour (already tinted)
 * bits 48-51  sky light above the segment top
 * bits 52-55  block light
 * bits 56-58  material (see MAT_*)
 * bit  59     "cap" flag: thin surface layer (grass/sand/snow) over a body segment
 * </pre>
 *
 * Segments in a column are stored top to bottom and never overlap.
 */
public final class Seg {
	public static final int Y_OFFSET = 2048;
	public static final int MIN_Y = -2048;
	public static final int MAX_Y = 2047;

	public static final int MAT_SOLID = 0;
	public static final int MAT_WATER = 1;
	public static final int MAT_LEAVES = 2;
	public static final int MAT_LAVA = 3;

	private Seg() {}

	public static long make(int top, int bottom, int rgb, int sky, int block, int mat, boolean cap) {
		return ((long) (clampY(top) + Y_OFFSET))
			| ((long) (clampY(bottom) + Y_OFFSET) << 12)
			| ((long) (rgb & 0xFFFFFF) << 24)
			| ((long) (sky & 15) << 48)
			| ((long) (block & 15) << 52)
			| ((long) (mat & 7) << 56)
			| (cap ? 1L << 59 : 0L);
	}

	public static int top(long s) { return (int) (s & 0xFFF) - Y_OFFSET; }
	public static int bottom(long s) { return (int) ((s >>> 12) & 0xFFF) - Y_OFFSET; }
	public static int rgb(long s) { return (int) ((s >>> 24) & 0xFFFFFF); }
	public static int sky(long s) { return (int) ((s >>> 48) & 15); }
	public static int block(long s) { return (int) ((s >>> 52) & 15); }
	public static int mat(long s) { return (int) ((s >>> 56) & 7); }
	public static boolean cap(long s) { return (s & (1L << 59)) != 0; }
	public static int height(long s) { return top(s) - bottom(s) + 1; }

	public static long withRange(long s, int top, int bottom) {
		return (s & ~0xFFFFFFL) | (clampY(top) + Y_OFFSET) | ((long) (clampY(bottom) + Y_OFFSET) << 12);
	}

	public static long withCap(long s, boolean cap) {
		return cap ? s | (1L << 59) : s & ~(1L << 59);
	}

	public static long withLight(long s, int sky, int block) {
		return (s & ~(0xFFL << 48)) | ((long) (sky & 15) << 48) | ((long) (block & 15) << 52);
	}

	public static int clampY(int y) {
		return y < MIN_Y ? MIN_Y : Math.min(y, MAX_Y);
	}
}
