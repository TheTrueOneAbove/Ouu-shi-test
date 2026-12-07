package dev.farview.core;

/**
 * A column segment: a vertical run of "stuff" packed into one long.
 *
 * <pre>
 * bits  0-11  top y (inclusive)    stored as y + 2048
 * bits 12-23  bottom y (inclusive) stored as y + 2048
 * bits 24-41  RGB colour, 6 bits per channel (already tinted; the flat colour seen from far away)
 * bits 42-45  sky light above the segment top
 * bits 46-49  block light
 * bits 50-51  material (see MAT_*)
 * bit  52     "cap" flag: thin surface layer (grass/sand/snow) over a body segment
 * bits 53-63  texture: block appearance id (0 = none, flat colour only), see BlockColors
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

	public static final int MAX_TEX = 2047;
	private static final long CAP_BIT = 1L << 52;

	private Seg() {}

	public static long make(int top, int bottom, int rgb, int sky, int block, int mat, boolean cap) {
		return make(top, bottom, rgb, sky, block, mat, cap, 0);
	}

	public static long make(int top, int bottom, int rgb, int sky, int block, int mat, boolean cap, int tex) {
		return ((long) (clampY(top) + Y_OFFSET))
			| ((long) (clampY(bottom) + Y_OFFSET) << 12)
			| ((long) pack666(rgb) << 24)
			| ((long) (sky & 15) << 42)
			| ((long) (block & 15) << 46)
			| ((long) (mat & 3) << 50)
			| (cap ? CAP_BIT : 0L)
			| ((long) (tex & MAX_TEX) << 53);
	}

	private static int pack666(int rgb) {
		int r = (rgb >>> 16) & 0xFF, g = (rgb >>> 8) & 0xFF, b = rgb & 0xFF;
		return (r >> 2) << 12 | (g >> 2) << 6 | (b >> 2); // exact inverse of expand6, so repacking never drifts
	}

	private static int expand6(int c) {
		return (c << 2) | (c >> 4);
	}

	/** The colour exactly as stored (quantized to 6 bits per channel). */
	public static int quantize(int rgb) {
		int p = pack666(rgb);
		return expand6(p >> 12) << 16 | expand6((p >> 6) & 63) << 8 | expand6(p & 63);
	}

	public static int top(long s) { return (int) (s & 0xFFF) - Y_OFFSET; }
	public static int bottom(long s) { return (int) ((s >>> 12) & 0xFFF) - Y_OFFSET; }
	public static int rgb(long s) {
		int p = (int) ((s >>> 24) & 0x3FFFF);
		return expand6(p >> 12) << 16 | expand6((p >> 6) & 63) << 8 | expand6(p & 63);
	}
	public static int sky(long s) { return (int) ((s >>> 42) & 15); }
	public static int block(long s) { return (int) ((s >>> 46) & 15); }
	public static int mat(long s) { return (int) ((s >>> 50) & 3); }
	public static boolean cap(long s) { return (s & CAP_BIT) != 0; }
	public static int tex(long s) { return (int) (s >>> 53); }
	public static int height(long s) { return top(s) - bottom(s) + 1; }

	/** Everything that decides how a top face looks (colour, texture, light, material), for greedy merging. */
	public static long lookKey(long s) {
		return s & ~(0xFFFL << 12) & ~CAP_BIT; // everything but the bottom y and the cap flag
	}

	public static long withRange(long s, int top, int bottom) {
		return (s & ~0xFFFFFFL) | (clampY(top) + Y_OFFSET) | ((long) (clampY(bottom) + Y_OFFSET) << 12);
	}

	public static long withCap(long s, boolean cap) {
		return cap ? s | CAP_BIT : s & ~CAP_BIT;
	}

	public static long withLight(long s, int sky, int block) {
		return (s & ~(0xFFL << 42)) | ((long) (sky & 15) << 42) | ((long) (block & 15) << 46);
	}

	public static int clampY(int y) {
		return y < MIN_Y ? MIN_Y : Math.min(y, MAX_Y);
	}
}
