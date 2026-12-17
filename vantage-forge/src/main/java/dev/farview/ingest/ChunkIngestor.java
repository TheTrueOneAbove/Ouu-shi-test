package dev.farview.ingest;

import dev.farview.color.BiomeTint;
import dev.farview.color.BlockColors;
import dev.farview.core.Columns;
import dev.farview.core.Seg;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;

/** Turns a chunk snapshot into 16x16 level-0 columns. */
public final class ChunkIngestor {
	private ChunkIngestor() {}

	private static final int MAX_RUNS = 96;

	private static final class Runs {
		final int[] top = new int[MAX_RUNS], bottom = new int[MAX_RUNS];
		final int[] topInfo = new int[MAX_RUNS], bodyInfo = new int[MAX_RUNS];
		final int[] mat = new int[MAX_RUNS], emit = new int[MAX_RUNS];
		final int[] topTex = new int[MAX_RUNS], bodyTex = new int[MAX_RUNS];
		int n;
	}

	private static final ThreadLocal<Runs[]> RUNS = ThreadLocal.withInitial(() -> {
		Runs[] r = new Runs[256];
		for (int i = 0; i < 256; i++) r[i] = new Runs();
		return r;
	});

	/** @return 256 columns indexed z * 16 + x, each top-down segments. */
	public static long[][] voxelize(ChunkSnapshot snap, BlockColors.Table table, boolean caveCulling, int maxSegs) {
		Runs[] all = RUNS.get();
		int minY = snap.minY();
		int nSec = snap.blocks.length;
		boolean lit = ChunkSnapshot.captureLight;

		for (int z = 0; z < 16; z++) {
			for (int x = 0; x < 16; x++) {
				Runs r = all[(z << 4) | x];
				r.n = 0;
				boolean in = false;
				int curMat = -1;
				for (int si = nSec - 1; si >= 0; si--) {
					PalettedContainer<BlockState> pc = snap.blocks[si];
					int baseY = (snap.minSectionY + si) << 4;
					if (pc == null) {
						if (in) {
							r.bottom[r.n++] = baseY + 16;
							in = false;
						}
						continue;
					}
					for (int ly = 15; ly >= 0; ly--) {
						BlockState state = pc.get(x, ly, z);
						int info = table.info(state);
						int y = baseY + ly;
						if (BlockColors.renderable(info)) {
							int m = BlockColors.material(info);
							if (!in || m != curMat) {
								if (in) r.bottom[r.n++] = y + 1;
								if (r.n >= MAX_RUNS - 1) { in = false; break; }
								r.top[r.n] = y;
								r.topInfo[r.n] = info;
								r.topTex[r.n] = table.tex(state);
								r.bodyInfo[r.n] = 0;
								r.bodyTex[r.n] = 0;
								r.mat[r.n] = m;
								r.emit[r.n] = m == Seg.MAT_LAVA ? 15 : 0;
								if (lit) r.emit[r.n] = Math.max(r.emit[r.n], snap.blockLightAt(x, y + 1, z));
								in = true;
								curMat = m;
							} else if (y == r.top[r.n] - 1) {
								r.bodyInfo[r.n] = info;
								r.bodyTex[r.n] = table.tex(state);
							}
							int e = table.emission(state);
							if (e > r.emit[r.n]) r.emit[r.n] = e;
						} else if (in) {
							r.bottom[r.n++] = y + 1;
							in = false;
						}
					}
				}
				if (in) r.bottom[r.n++] = minY;
			}
		}

		if (caveCulling) fillCaves(all, minY);

		long[][] out = new long[256][];
		int wx0 = snap.chunkX << 4, wz0 = snap.chunkZ << 4;
		long[] tmp = new long[MAX_RUNS * 2];
		for (int z = 0; z < 16; z++) {
			for (int x = 0; x < 16; x++) {
				Runs r = all[(z << 4) | x];
				int n = 0;
				for (int i = 0; i < r.n; i++) {
					int top = r.top[i], bottom = r.bottom[i];
					if (bottom > top) continue;
					// Under leaves (a tree trunk) there is still plenty of sky light; under solid rock much less.
					int sky = i == 0 ? 15 : (r.mat[i - 1] == Seg.MAT_LEAVES || r.mat[i - 1] == Seg.MAT_WATER ? 13 : 7);
					// shortcut: blends within the chunk only (neighbours are not in the snapshot), a seam can remain on chunk borders
					BiomeTint.Sampler biome = (bx, bz) -> snap.biome(net.minecraft.util.Mth.clamp(bx - wx0, 0, 15), top, net.minecraft.util.Mth.clamp(bz - wz0, 0, 15));
					int rgb = BiomeTint.color(r.topInfo[i], biome, wx0 + x, wz0 + z, 4);
					int body = r.bodyInfo[i];
					if (body != 0 && top > bottom) {
						int bodyRgb = BiomeTint.color(body, biome, wx0 + x, wz0 + z, 4);
						if (bodyRgb != rgb || r.bodyTex[i] != r.topTex[i]) {
							tmp[n++] = Seg.make(top, top, rgb, sky, r.emit[i], r.mat[i], true, r.topTex[i]);
							tmp[n++] = Seg.make(top - 1, bottom, bodyRgb, sky, r.emit[i], BlockColors.material(body), false, r.bodyTex[i]);
							continue;
						}
					}
					tmp[n++] = Seg.make(top, bottom, rgb, sky, r.emit[i], r.mat[i], false, r.topTex[i]);
				}
				long[] col = java.util.Arrays.copyOf(tmp, n);
				out[(z << 4) | x] = Columns.limit(col, maxSegs);
			}
		}
		return out;
	}

	/**
	 * Close air gaps that sit well below the surrounding surface: enclosed caves are invisible from a distance,
	 * and dropping them removes most underground geometry. Overhangs and cave mouths near the surface stay.
	 */
	private static void fillCaves(Runs[] all, int minY) {
		int[] surface = new int[256];
		// The ground, not the tree canopy on it: air under leaves is open, not an enclosed cave.
		for (int i = 0; i < 256; i++) {
			Runs q = all[i];
			int g = minY;
			for (int k = 0; k < q.n; k++) {
				if (q.mat[k] != Seg.MAT_LEAVES) { g = q.top[k]; break; }
			}
			surface[i] = g;
		}
		for (int z = 0; z < 16; z++) {
			for (int x = 0; x < 16; x++) {
				Runs r = all[(z << 4) | x];
				if (r.n < 2) continue;
				int hMin = Integer.MAX_VALUE;
				for (int dz = -1; dz <= 1; dz++) {
					for (int dx = -1; dx <= 1; dx++) {
						int nx = net.minecraft.util.Mth.clamp(x + dx, 0, 15), nz = net.minecraft.util.Mth.clamp(z + dz, 0, 15);
						hMin = Math.min(hMin, surface[(nz << 4) | nx]);
					}
				}
				int w = 0;
				for (int i = 0; i < r.n; i++) {
					// Never fill the space under leaves or water (tree trunks, sea floors): it is open to see.
					if (w > 0 && r.mat[w - 1] != Seg.MAT_LEAVES && r.mat[w - 1] != Seg.MAT_WATER) {
						int gapTop = r.bottom[w - 1] - 1;
						if (gapTop < hMin - 3) {
							// Enclosed: merge this run into the one above.
							r.bottom[w - 1] = r.bottom[i];
							r.emit[w - 1] = Math.max(r.emit[w - 1], r.emit[i]);
							continue;
						}
					}
					if (w != i) {
						r.top[w] = r.top[i];
						r.bottom[w] = r.bottom[i];
						r.topInfo[w] = r.topInfo[i];
						r.bodyInfo[w] = r.bodyInfo[i];
						r.topTex[w] = r.topTex[i];
						r.bodyTex[w] = r.bodyTex[i];
						r.mat[w] = r.mat[i];
						r.emit[w] = r.emit[i];
					}
					w++;
				}
				r.n = w;
			}
		}
	}
}
