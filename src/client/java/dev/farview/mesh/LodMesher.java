package dev.farview.mesh;

import dev.farview.core.NodeData;
import dev.farview.core.NodeKey;
import dev.farview.core.Seg;
import java.nio.ByteBuffer;
import org.lwjgl.system.MemoryUtil;

/**
 * Builds GPU quads for one node.
 *
 * <p>Quad record, 16 bytes, read as a per-instance vertex attribute (the vertex shader expands each quad
 * into 4 corners from gl_VertexID, so there is no per-vertex data and no index buffer):
 * <pre>
 *   short x, y, z   min corner; x/z in column units of the node's level, relative to the render origin
 *   short meta      face(3) | level(4) | skyLight(4) | blockLight(4)
 *   ushort w, h     size: w along the face's horizontal axis (columns, low 6 bits; the high 10 bits hold
 *                   the low bits of the texture id), h along its second axis (columns for up/down faces,
 *                   blocks for side faces)
 *   rgba8 colour    flat colour; A = material (bits 0-1) | texture id bit 10 (bit 2) | under water (bit 3)
 * </pre>
 * Faces are grouped DOWN, UP, NORTH, SOUTH, WEST, EAST so the renderer can skip whole groups that face
 * away from the camera, followed by one group with every water face (drawn translucent, after the rest).
 *
 * <p>Water is see-through: only solid neighbours hide a solid face, so the sea floor and underwater cliffs
 * are meshed; water faces are only emitted where water meets air.
 */
public final class LodMesher {
	public static final int DOWN = 0, UP = 1, NORTH = 2, SOUTH = 3, WEST = 4, EAST = 5;
	/** Extra group after the six opaque face groups: all water faces, drawn translucent. */
	public static final int WATER_GROUP = 6;
	public static final int GROUPS = 7;

	/**
	 * Shader-pack mode: geometry is expanded to ordinary textured quads, and an atlas sprite cannot repeat across
	 * a merged quad. So textured faces stay one column (one tile) each, and near wall pieces one block high.
	 */
	public static volatile boolean tiled;

	private LodMesher() {}

	/** Growable quad lists, one per face, reused per thread. */
	static final class Lists {
		final long[][] a = new long[GROUPS][];
		final long[][] b = new long[GROUPS][];
		final int[] n = new int[GROUPS];
		/** Faces being emitted are under water (marked so a shader pack's clear water can tint them by depth). */
		boolean wet;

		Lists() {
			for (int i = 0; i < GROUPS; i++) {
				a[i] = new long[1024];
				b[i] = new long[1024];
			}
		}

		void add(int face, long first, long second) {
			int i = n[face];
			if (i == a[face].length) {
				a[face] = java.util.Arrays.copyOf(a[face], i * 2);
				b[face] = java.util.Arrays.copyOf(b[face], i * 2);
			}
			a[face][i] = first;
			b[face][i] = second;
			n[face] = i + 1;
		}
	}

	private static final ThreadLocal<Lists> LISTS = ThreadLocal.withInitial(Lists::new);
	private static final ThreadLocal<long[]> TOPKEY = ThreadLocal.withInitial(() -> new long[NodeData.COLUMNS]);
	private static final ThreadLocal<boolean[]> USED = ThreadLocal.withInitial(() -> new boolean[NodeData.COLUMNS]);

	/**
	 * @param nb neighbours at the same level: index 0 = north (z-1), 1 = south (z+1), 2 = west (x-1), 3 = east (x+1);
	 *           null when not loaded
	 * @param originX render origin in blocks (multiple of the coarsest node span)
	 */
	public static Mesh build(NodeData d, NodeData[] nb, int level, int nodeX, int nodeZ, int originX, int originZ,
							 int worldMinY, int dataVersion, int originId) {
		Lists L = LISTS.get();
		java.util.Arrays.fill(L.n, 0);
		int unitX = nodeX * 32 - (originX >> level);
		int unitZ = nodeZ * 32 - (originZ >> level);
		int skirt = Math.max(4, 2 << level);
		int lvlBits = (level & 15) << 3;

		// ---- Up faces of each column's topmost segment, and of the sea floor right under surface water:
		// greedy rectangles ----
		L.wet = false;
		greedyUp(L, d, false, unitX, unitZ, lvlBits);
		L.wet = true;
		greedyUp(L, d, true, unitX, unitZ, lvlBits);
		L.wet = false;

		// ---- Everything else per column ----
		for (int z = 0; z < 32; z++) {
			for (int x = 0; x < 32; x++) {
				int c = (z << 5) | x;
				int s = d.start(c), e = d.end(c);
				for (int i = s; i < e; i++) {
					long seg = d.seg(i);
					int top = Seg.top(seg), bottom = Seg.bottom(seg);
					boolean water = Seg.mat(seg) == Seg.MAT_WATER;
					L.wet = i > s && Seg.mat(d.seg(s)) == Seg.MAT_WATER;
					// Up face of lower segments (topmost handled by the greedy pass): where there is a gap above,
					// or where water lies on top of something solid (the sea floor).
					boolean underSurfaceWater = i == s + 1 && floorUnderWater(d, c);
					if (i > s && !underSurfaceWater && (Seg.bottom(d.seg(i - 1)) > top + 1
						|| (!water && Seg.mat(d.seg(i - 1)) == Seg.MAT_WATER))) {
						quad(L, UP, unitX + x, top + 1, unitZ + z, lvlBits, seg, 1, 1);
					}
					// Down face, unless resting on the next segment or the world floor.
					boolean floor = i + 1 < e ? Seg.top(d.seg(i + 1)) >= bottom - 1 : bottom <= worldMinY;
					if (!floor && !water) quad(L, DOWN, unitX + x, bottom, unitZ + z, lvlBits, seg, 1, 1);

					// Sides. "Topmost" = the surface you see from above, i.e. under any surface water.
					boolean surface = i == s || underSurfaceWater;
					side(L, NORTH, seg, top, bottom, d, nb[0], x, z - 1, unitX + x, unitZ + z, lvlBits, skirt, surface);
					side(L, SOUTH, seg, top, bottom, d, nb[1], x, z + 1, unitX + x, unitZ + z + 1, lvlBits, skirt, surface);
					side(L, WEST, seg, top, bottom, d, nb[2], x - 1, z, unitX + x, unitZ + z, lvlBits, skirt, surface);
					side(L, EAST, seg, top, bottom, d, nb[3], x + 1, z, unitX + x + 1, unitZ + z, lvlBits, skirt, surface);
				}
			}
		}

		L.wet = false;
		if (!tiled) {
			for (int f = NORTH; f <= EAST; f++) mergeRuns(L, f, f <= SOUTH, true);
			// Flat faces the greedy pass did not cover (ground under tree canopies and overhangs, undersides of
			// leaves and ledges): join rows along x, then stack equal rows along z.
			for (int f = DOWN; f <= UP; f++) {
				mergeRuns(L, f, true, true);
				mergeRuns(L, f, false, false);
			}
		}
		int total = 0;
		for (int f = 0; f < GROUPS; f++) total += L.n[f];
		int[] counts = L.n.clone();
		ByteBuffer buf = null;
		if (total > 0) {
			buf = MemoryUtil.memAlloc(total * Mesh.QUAD_BYTES);
			for (int f = 0; f < GROUPS; f++) {
				long[] fa = L.a[f], fb = L.b[f];
				for (int i = 0, n = L.n[f]; i < n; i++) {
					buf.putLong(fa[i]);
					buf.putLong(fb[i]);
				}
			}
			buf.flip();
		}
		return new Mesh(buf, counts, total, dataVersion, originId, d.minY, d.maxY);
	}

	/**
	 * Joins neighbouring quads of one face group that line up and look the same into one longer quad (up to 63).
	 * Cliffs, hillsides and forest floors are mostly long runs, so this removes a large share of all quads, which
	 * is what costs frame time on phones.
	 * @param alongX run direction: x (else z); the other horizontal axis and y must match
	 * @param sizeW  the run length is the quad's width field (else its height field)
	 */
	static void mergeRuns(Lists L, int f, boolean alongX, boolean sizeW) {
		int n = L.n[f];
		if (n < 2) return;
		long[] a = L.a[f], b = L.b[f];
		long[] keys = new long[n];
		for (int i = 0; i < n; i++) {
			long first = a[i];
			long x = first & 0xFFFF, y = (first >>> 16) & 0xFFFF, z = (first >>> 32) & 0xFFFF;
			long along = alongX ? x : z, plane = alongX ? z : x;
			keys[i] = ((plane & 63) << 48) | (y << 32) | ((along & 31) << 27) | i;
		}
		java.util.Arrays.sort(keys);
		long sizeMask = sizeW ? 0x3FL : 0xFFFFL << 16;
		int shift = sizeW ? 0 : 16;
		long[] oa = new long[n], ob = new long[n];
		int m = 0;
		long lineMask = ~((1L << 27) - 1) & ~(31L << 27);
		long prevLine = -1;
		int runAlong = 0, runW = 0, runHead = -1;
		for (int k = 0; k < n; k++) {
			long key = keys[k];
			int i = (int) (key & ((1 << 27) - 1));
			long line = key & lineMask;
			int along = (int) ((key >>> 27) & 31);
			long fa = a[i], fb = b[i];
			if (runHead >= 0 && line == prevLine && along == runAlong + runW && runW < 63
				&& ((fb ^ ob[runHead]) & ~sizeMask) == 0 && ((fa ^ oa[runHead]) >>> 48) == 0) {
				runW += (int) ((fb & sizeMask) >>> shift);
				if (runW <= 63) {
					ob[runHead] = (ob[runHead] & ~sizeMask) | ((long) runW << shift);
					continue;
				}
			}
			oa[m] = fa;
			ob[m] = fb;
			runHead = m++;
			runAlong = along;
			runW = (int) ((fb & sizeMask) >>> shift);
			prevLine = line;
		}
		L.a[f] = oa;
		L.b[f] = ob;
		L.n[f] = m;
	}

	/** True when the column's top segment is water resting directly on a non-water segment. */
	private static boolean floorUnderWater(NodeData d, int c) {
		int s = d.start(c);
		if (d.end(c) - s < 2) return false;
		long w = d.seg(s), f = d.seg(s + 1);
		return Seg.mat(w) == Seg.MAT_WATER && Seg.mat(f) != Seg.MAT_WATER && Seg.bottom(w) == Seg.top(f) + 1;
	}

	private static void greedyUp(Lists L, NodeData d, boolean seaFloor, int unitX, int unitZ, int lvlBits) {
		long[] key = TOPKEY.get();
		boolean[] used = USED.get();
		for (int c = 0; c < NodeData.COLUMNS; c++) {
			used[c] = false;
			int s = d.start(c);
			if (s == d.end(c) || (seaFloor && !floorUnderWater(d, c))) { key[c] = 0; used[c] = true; continue; }
			long seg = d.seg(seaFloor ? s + 1 : s);
			// key: top y + colour + texture + light + material.
			key[c] = Seg.lookKey(seg);
		}
		for (int z = 0; z < 32; z++) {
			for (int x = 0; x < 32; x++) {
				int c = (z << 5) | x;
				long k = key[c];
				if (used[c]) continue;
				int w = 1;
				boolean single = tiled && Seg.tex(d.seg(d.start(c) + (seaFloor ? 1 : 0))) != 0;
				while (!single && x + w < 32 && !used[c + w] && key[c + w] == k) w++;
				int h = 1;
				outer:
				while (!single && z + h < 32) {
					int row = ((z + h) << 5) | x;
					for (int i = 0; i < w; i++) if (used[row + i] || key[row + i] != k) break outer;
					h++;
				}
				for (int dz = 0; dz < h; dz++) for (int dx = 0; dx < w; dx++) used[((z + dz) << 5) | (x + dx)] = true;
				long seg = d.seg(d.start(c) + (seaFloor ? 1 : 0));
				quad(L, UP, unitX + x, Seg.top(seg) + 1, unitZ + z, lvlBits, seg, w, h);
			}
		}
	}

	/**
	 * Emit the parts of [bottom, top] on one side of a column that the neighbouring column does not cover.
	 * At node borders a short skirt is always kept so that neighbours drawn at a different LOD level never
	 * leave cracks.
	 */
	private static void side(Lists L, int face, long seg, int top, int bottom, NodeData self, NodeData other,
							 int nx, int nz, int qx, int qz, int lvlBits, int skirt, boolean topmost) {
		NodeData src;
		boolean border = nx < 0 || nx > 31 || nz < 0 || nz > 31;
		if (border) {
			src = other;
			nx &= 31;
			nz &= 31;
		} else {
			src = self;
		}
		boolean water = Seg.mat(seg) == Seg.MAT_WATER;
		if (src == null || !src.known(NodeData.idx(nx, nz))) {
			// Unknown neighbour: emit a skirt rather than a full-height wall (water needs none: it is flat).
			if (water) return;
			int b = Math.max(bottom, top - skirt);
			sideQuad(L, face, seg, b, top, qx, qz, lvlBits);
			return;
		}
		int nc = NodeData.idx(nx, nz);
		// Light the side from the air in front of it: where the neighbour's surface is lower, that air is open
		// to the sky (tree trunks, cliff faces), even if this segment itself is covered from above.
		int ns = src.start(nc);
		if (ns < src.end(nc) && Seg.top(src.seg(ns)) < top) {
			int open = Seg.sky(src.seg(ns));
			if (open > Seg.sky(seg)) seg = Seg.withLight(seg, open, Seg.block(seg));
		} else if (ns == src.end(nc) && Seg.sky(seg) < 15) {
			seg = Seg.withLight(seg, 15, Seg.block(seg));
		}
		int curTop = top;
		for (int i = src.start(nc), e = src.end(nc); i < e && curTop >= bottom; i++) {
			long o = src.seg(i);
			// Water hides only water (and is hidden by anything); solid faces show through water.
			if (!water && Seg.mat(o) == Seg.MAT_WATER) continue;
			int ot = Seg.top(o), ob = Seg.bottom(o);
			if (ob > curTop) continue;
			if (ot < bottom) break;
			if (ot < curTop) sideQuad(L, face, seg, Math.max(ot + 1, bottom), curTop, qx, qz, lvlBits);
			curTop = Math.min(curTop, ob - 1);
		}
		if (curTop >= bottom) sideQuad(L, face, seg, bottom, curTop, qx, qz, lvlBits);
		else if (border && topmost && !water) {
			// Fully covered at a node border: still drop a short skirt (in the surface colour, reaching below a
			// thin cap) so neighbours drawn at a different LOD level never show cracks.
			sideQuad(L, face, seg, top - skirt, top, qx, qz, lvlBits);
		}
	}

	private static void sideQuad(Lists L, int face, long seg, int from, int to, int qx, int qz, int lvlBits) {
		if (to < from) return;
		int n = to - from + 1;
		if (tiled && lvlBits == 0 && Seg.tex(seg) != 0 && n <= 16) {
			for (int y = from; y <= to; y++) quad(L, face, qx, y, qz, lvlBits, seg, 1, 1);
			return;
		}
		quad(L, face, qx, from, qz, lvlBits, seg, 1, n);
	}

	private static void quad(Lists L, int face, int x, int y, int z, int lvlBits, long seg, int w, int h) {
		int meta = face | lvlBits | (Seg.sky(seg) << 7) | (Seg.block(seg) << 11);
		long first = (x & 0xFFFFL) | ((long) (y & 0xFFFF) << 16) | ((long) (z & 0xFFFF) << 32) | ((long) (meta & 0xFFFF) << 48);
		int rgb = Seg.rgb(seg);
		int tex = Seg.tex(seg);
		// RGBA8 in memory order R, G, B, A (little-endian int: A<<24 | B<<16 | G<<8 | R).
		int a = Seg.mat(seg) | ((tex >> 10) & 1) << 2 | (L.wet && Seg.mat(seg) != Seg.MAT_WATER ? 8 : 0);
		int rgba = ((rgb >>> 16) & 0xFF) | (rgb & 0xFF00) | ((rgb & 0xFF) << 16) | (a << 24);
		int wt = (w & 63) | (tex & 0x3FF) << 6;
		long second = (wt & 0xFFFFL) | ((long) (h & 0xFFFF) << 16) | ((long) rgba << 32);
		L.add(Seg.mat(seg) == Seg.MAT_WATER ? WATER_GROUP : face, first, second);
	}

	/** Render origin used for quad coordinates: snapped to the coarsest node grid. */
	public static int snapOrigin(double camera) {
		int grid = NodeKey.span(NodeKey.MAX_LEVEL);
		return (int) Math.round(camera / grid) * grid;
	}
}
