package dev.farview.v;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.RandomState;

/** Small API differences between game versions (26.2 variant). */
public final class Compat {
	private Compat() {}

	/** Single-point height queries fall back to vanilla's slow per-column path here: keep far sampling sparse. */
	public static final boolean CHEAP_POINTS = false;

	public interface BiomeSampler {
		Holder<Biome> get(int qx, int qy, int qz);
	}

	public static BiomeSampler biomeSampler(net.minecraft.world.level.chunk.ChunkGenerator generator, RandomState random) {
		BiomeSource source = generator.getBiomeSource();
		Climate.Sampler sampler = random.sampler();
		return (x, y, z) -> source.getNoiseBiome(x, y, z, sampler);
	}

	public static net.minecraft.core.HolderLookup.Provider builtinRegistries() {
		return net.minecraft.data.registries.VanillaRegistries.createLookup();
	}

	@SuppressWarnings({"rawtypes", "unchecked"})
	public static RandomState randomState(net.minecraft.world.level.levelgen.NoiseGeneratorSettings settings,
			net.minecraft.core.HolderGetter reg, long seed) {
		return RandomState.create(settings, reg, seed);
	}

	private static java.lang.reflect.Method interpState;
	private static java.lang.reflect.Field fluidPicker;

	/**
	 * Heights of a g x g grid of columns (at minX + i*step), exactly as vanilla's OCEAN_FLOOR_WG getBaseHeight, but
	 * from one interpolated noise grid per chunk (exactly like vanilla filling a chunk; aquifers are per chunk)
	 * instead of one per column: neighbouring columns share their noise corners. Only pays off while columns are at most a cell apart; null
	 * (caller falls back to per-column queries) for wider steps, other generators or any failure.
	 */
	@SuppressWarnings({"unchecked", "rawtypes"})
	public static int[] heights(net.minecraft.world.level.chunk.ChunkGenerator gen, RandomState rs,
								net.minecraft.world.level.LevelHeightAccessor level, int minX, int minZ, int g, int step) {
		if (step > 4 || !(gen instanceof net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator nb)) return null;
		try {
			if (interpState == null) {
				for (java.lang.reflect.Method m : net.minecraft.world.level.levelgen.NoiseChunk.class.getDeclaredMethods())
					if (m.getParameterCount() == 0 && m.getReturnType() == net.minecraft.world.level.block.state.BlockState.class) { m.setAccessible(true); interpState = m; }
				for (java.lang.reflect.Field f : net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator.class.getDeclaredFields())
					if (f.getType() == java.util.function.Supplier.class) { f.setAccessible(true); fluidPicker = f; }
			}
			var settings = nb.generatorSettings().value();
			var ns = settings.noiseSettings().clampToHeightAccessor(level);
			int cw = ns.getCellWidth(), ch = ns.getCellHeight();
			int cellMinY = Math.floorDiv(ns.minY(), ch), cellsY = Math.floorDiv(ns.height(), ch);
			if (cellsY <= 0) return null;
			int maxX = minX + (g - 1) * step, maxZ = minZ + (g - 1) * step;
			int n = 16 / cw;
			var picker = (net.minecraft.world.level.levelgen.Aquifer.FluidPicker) ((java.util.function.Supplier<?>) fluidPicker.get(nb)).get();
			var solid = net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR_WG.isOpaque();
			var def = settings.defaultBlock();
			int[] out = new int[g * g];
			java.util.Arrays.fill(out, ns.minY());
			int[] colsI = new int[g], colsJ = new int[g];
			int[] pend = new int[g * g];
			for (int chX = Math.floorDiv(minX, 16); chX <= Math.floorDiv(maxX, 16); chX++)
			for (int chZ = Math.floorDiv(minZ, 16); chZ <= Math.floorDiv(maxZ, 16); chZ++) {
				int cx0 = chX * n, cz0 = chZ * n;
				var nc = new net.minecraft.world.level.levelgen.NoiseChunk(n, rs, cx0 * cw, cz0 * cw, ns,
					new net.minecraft.world.level.levelgen.Beardifier((it.unimi.dsi.fastutil.objects.ObjectListIterator) it.unimi.dsi.fastutil.objects.ObjectLists.emptyList().iterator(),
						(it.unimi.dsi.fastutil.objects.ObjectListIterator) it.unimi.dsi.fastutil.objects.ObjectLists.emptyList().iterator()), settings, picker,
					net.minecraft.world.level.levelgen.blending.Blender.empty());
				nc.initializeForFirstCellX();
				try {
					for (int cx = 0; cx < n; cx++) {
						nc.advanceCellX(cx);
						int bx = (cx0 + cx) * cw;
						int ni = 0;
						for (int i = 0; i < g; i++) { int x = minX + i * step; if (x >= bx && x < bx + cw) colsI[ni++] = i; }
						if (ni > 0) for (int cz = 0; cz < n; cz++) {
							int bz = (cz0 + cz) * cw;
							int nj = 0;
							for (int j = 0; j < g; j++) { int z = minZ + j * step; if (z >= bz && z < bz + cw) colsJ[nj++] = j; }
							if (nj == 0) continue;
							int left = 0;
							for (int a = 0; a < ni; a++) for (int b = 0; b < nj; b++) pend[left++] = colsJ[b] * g + colsI[a];
							for (int cy = cellsY - 1; cy >= 0 && left > 0; cy--) {
								nc.selectCellYZ(cy, cz);
								for (int yIn = ch - 1; yIn >= 0 && left > 0; yIn--) {
									int y = (cellMinY + cy) * ch + yIn;
									nc.updateForY(y, (double) yIn / ch);
									for (int p = 0; p < left; ) {
										int k = pend[p], x = minX + (k % g) * step, z = minZ + (k / g) * step;
										nc.updateForX(x, (double) (x - bx) / cw);
										nc.updateForZ(z, (double) (z - bz) / cw);
										var st = (net.minecraft.world.level.block.state.BlockState) interpState.invoke(nc);
										if (solid.test(st == null ? def : st)) { out[k] = y + 1; pend[p] = pend[--left]; }
										else p++;
									}
								}
							}
						}
						nc.swapSlices();
					}
				} finally {
					nc.stopInterpolation();
				}
			}
			return out;
		} catch (Throwable t) {
			return null;
		}
	}
}
