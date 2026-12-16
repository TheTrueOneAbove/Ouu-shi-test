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

	private static final float WATER_DROP = 1f / 9f;
	private ByteBuffer scratch = MemoryUtil.memAlloc(64 * 1024);

	/** Centre of a plain white texel in the block atlas; shader packs multiply it by the vertex colour. */
	public float u = 0.5f, v = 0.5f;
	/** Alpha written for water vertices. */
	public int waterAlpha = 180;
	/** Block texture lookup table (see BlockColors), or null. Set by the backend each frame. */
	public int[] table;
	public int tableW;
	/** The water texture's own opacity (0..1). */
	public float waterTexAlpha = 0.7f;

	private static float uv(int texel, boolean v) {
		int r = (texel >> 16) & 255, g = (texel >> 8) & 255, b = texel & 255, a = texel >>> 24;
		return (v ? b + a * 256 : r + g * 256) / 65535f;
	}

	private static int tintChannel(int c, int basis) {
		return Math.min(255, Math.round(c * 255f / Math.max(8, basis)));
	}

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
			int wt = in.getShort(o + 8) & 0xFFFF;
			int w = wt & 63, h = in.getShort(o + 10) & 0xFFFF;
			int r = in.get(o + 12) & 0xFF, g = in.get(o + 13) & 0xFF, b = in.get(o + 14) & 0xFF;
			int a8 = in.get(o + 15) & 0xFF, mat = a8 & 3;
			int tex = (wt >> 6) | (((a8 >> 2) & 1) << 10);
			int face = meta & 7;
			int level = (meta >> 3) & 15;
			int sky = (meta >> 7) & 15, blk = (meta >> 11) & 15;
			float s = 1 << level;
			boolean flip = face == 1 || face == 2 || face == 5;
			int alpha = mat == 1 ? waterAlpha : 255;
			// Real block texture for single-tile faces (the mesher keeps textured faces one tile each).
			float qu0 = u, qv0 = v, qu1 = u, qv1 = v;
			boolean textured = false;
			int[] tab = table;
			if (tab != null && tex > 0 && tex < tableW && w == 1 && h == 1 && mat != 2) {
				int slot = face == 1 ? 0 : (face == 0 ? 2 : 1);
				int a0 = tab[(2 * slot) * tableW + tex], a1 = tab[(2 * slot + 1) * tableW + tex];
				if (a0 != 0 || a1 != 0) {
					qu0 = uv(a0, false); qv0 = uv(a0, true); qu1 = uv(a1, false); qv1 = uv(a1, true);
					// A hair inside the tile so linear filtering never bleeds the neighbouring sprite in.
					float eu = (qu1 - qu0) * 0.004f, ev = (qv1 - qv0) * 0.004f;
					qu0 += eu; qu1 -= eu; qv0 += ev; qv1 -= ev;
					int avg = tab[(6 + slot) * tableW + tex], basis = tab[6 * tableW + tex] & 0xFFFFFF;
					if ((avg >>> 24) != 0) {
						// The stored colour is (top texture average x biome tint): dividing recovers the tint.
						r = tintChannel(r, (basis >> 16) & 255); g = tintChannel(g, (basis >> 8) & 255); b = tintChannel(b, basis & 255);
					} else {
						r = g = b = 255;
					}
					textured = true;
					if (mat == 1) alpha = Math.round(net.minecraft.util.Mth.clamp(waterAlpha / (255f * Math.max(0.05f, waterTexAlpha)), 0f, 1f) * 255f);
				}
			}
			if (waterEntity >= 0 && (a8 & 8) != 0) {
				// Pack water (e.g. BSL) fogs only real terrain and shows LOD sea floors clear: tint them toward deep
				// water by depth (sky light fades one level per block under water).
				float f = Math.min(1f, 0.5f + (15 - sky) / 12f); // full deep blue from ~6 blocks down
				r = Math.round(r * (1 - f) + 18 * f); g = Math.round(g * (1 - f) + 48 * f); b = Math.round(b * (1 - f) + 92 * f);
			}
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
				// Water's surface is 1/9 block below the top of its block, like real water.
				if (mat == 1 && (face == 1 || (face >= 2 && cv > 0.5f))) py -= WATER_DROP;
				out.putFloat(px).putFloat(py).putFloat(pz);
				float tu = u, tv = v;
				if (textured) {
					float sx, sy;
					if (face < 2) { sx = cu; sy = cv; }
					else if (face < 4) { sx = face == 2 ? 1 - cu : cu; sy = 1 - cv; }
					else { sx = face == 4 ? cu : 1 - cu; sy = 1 - cv; }
					tu = qu0 + sx * (qu1 - qu0);
					tv = qv0 + sy * (qv1 - qv0);
				}
				out.put((byte) r).put((byte) g).put((byte) b).put((byte) alpha);
				out.putFloat(tu).putFloat(tv);
				out.putShort((short) (blk * 16)).putShort((short) (sky * 16));
				out.put(n[0]).put(n[1]).put(n[2]).put((byte) 0);
				// mc_Entity: the pack's own id for water, so its water shader (waves, reflections) applies.
				out.putShort((short) (mat == 1 ? waterEntity : -1)).putShort((short) 0);
				out.putFloat(textured ? (qu0 + qu1) * 0.5f : u).putFloat(textured ? (qv0 + qv1) * 0.5f : v);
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
