package dev.farview.render;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.lwjgl.system.MemoryUtil;

/**
 * Turns packed 16-byte LOD quads into ordinary 4-vertex quads in the vertex layout shader packs expect
 * (Iris "terrain": Position, Color, UV0, UV2, Normal, mc_Entity, mc_midTexCoord, at_tangent, at_midBlock;
 * 52 bytes per vertex). Only used while a shader pack is active; the normal path never expands anything.
 *
 * <p>The corner maths matches the vertex shader of the instanced path exactly.
 */
public final class QuadExpander {
	public static final int VERTEX_BYTES = 52;
	public static final int QUAD_BYTES = VERTEX_BYTES * 4;

	private static final byte[][] NORMAL = {
		{0, -127, 0}, {0, 127, 0}, {0, 0, -127}, {0, 0, 127}, {-127, 0, 0}, {127, 0, 0}
	};
	private static final byte[][] TANGENT = {
		{127, 0, 0}, {127, 0, 0}, {-127, 0, 0}, {127, 0, 0}, {0, 0, 127}, {0, 0, -127}
	};
	// Corner order around the quad (a loop, so the default quad index pattern makes two triangles).
	private static final int[] CU = {0, 1, 1, 0};
	private static final int[] CV = {0, 0, 1, 1};

	private ByteBuffer scratch = MemoryUtil.memAlloc(64 * 1024);

	/** Centre of a plain white texel in the block atlas; shader packs multiply it by the vertex colour. */
	public float u = 0.5f, v = 0.5f;
	/** Alpha written for water vertices. */
	public int waterAlpha = 180;
	/** Shader pack block id for water (from the pack's block.properties), or -1. */
	public int waterEntity = -1;

	/**
	 * @return a buffer (owned by this expander, valid until the next call) holding {@code count * QUAD_BYTES}
	 *         bytes
	 */
	public ByteBuffer expand(ByteBuffer src, int count) {
		long need = (long) count * QUAD_BYTES;
		if (scratch.capacity() < need) {
			MemoryUtil.memFree(scratch);
			scratch = MemoryUtil.memAlloc((int) Math.max(need, scratch.capacity() * 2L));
		}
		ByteBuffer out = scratch;
		out.clear().order(ByteOrder.LITTLE_ENDIAN);
		ByteBuffer in = src.duplicate().order(ByteOrder.LITTLE_ENDIAN);
		int base = in.position();
		for (int q = 0; q < count; q++) {
			int o = base + q * 16;
			short qx = in.getShort(o), qy = in.getShort(o + 2), qz = in.getShort(o + 4);
			int meta = in.getShort(o + 6) & 0xFFFF;
			int w = in.getShort(o + 8) & 63, h = in.getShort(o + 10) & 0xFFFF;
			int r = in.get(o + 12) & 0xFF, g = in.get(o + 13) & 0xFF, b = in.get(o + 14) & 0xFF, mat = in.get(o + 15) & 3;
			int face = meta & 7;
			int level = (meta >> 3) & 15;
			int sky = (meta >> 7) & 15, blk = (meta >> 11) & 15;
			float s = 1 << level;
			boolean flip = face == 1 || face == 2 || face == 5;
			int alpha = mat == 1 ? waterAlpha : 255;
			byte[] n = NORMAL[face], t = TANGENT[face];
			for (int c = 0; c < 4; c++) {
				float cu = flip ? 1 - CU[c] : CU[c], cv = CV[c];
				float px = qx * s, py = qy, pz = qz * s;
				if (face < 2) {
					px += cu * w * s;
					pz += cv * h * s;
				} else if (face < 4) {
					px += cu * w * s;
					py += cv * h;
				} else {
					pz += cu * w * s;
					py += cv * h;
				}
				out.putFloat(px).putFloat(py).putFloat(pz);
				out.put((byte) r).put((byte) g).put((byte) b).put((byte) alpha);
				out.putFloat(u).putFloat(v);
				out.putShort((short) (blk * 16)).putShort((short) (sky * 16));
				out.put(n[0]).put(n[1]).put(n[2]).put((byte) 0);
				// mc_Entity: the pack's own id for water, so its water shader (waves, reflections) applies.
				out.putShort((short) (mat == 1 ? waterEntity : -1)).putShort((short) 0);
				out.putFloat(u).putFloat(v);
				out.put(t[0]).put(t[1]).put(t[2]).put((byte) 127);
				out.putInt(0);
			}
		}
		out.flip();
		return out;
	}

	public void close() {
		MemoryUtil.memFree(scratch);
	}
}
