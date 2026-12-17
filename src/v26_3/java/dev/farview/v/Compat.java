package dev.farview.v;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.levelgen.RandomState;

/** Small API differences between game versions (26.3 variant). */
public final class Compat {
	private Compat() {}

	/** Vanilla (or Sodium, which overwrites this) has built the section at pos and can draw it. */
	public static boolean sectionReady(net.minecraft.core.BlockPos pos) {
		return net.minecraft.client.Minecraft.getInstance().levelRenderer.isSectionCompiledAndVisible(pos, 0);
	}

	public interface BiomeSampler {
		Holder<Biome> get(int qx, int qy, int qz);
	}

	public static BiomeSampler biomeSampler(net.minecraft.world.level.chunk.ChunkGenerator generator, RandomState random) {
		BiomeResolver resolver = generator.getBiomeSource().createUncachedResolver(random);
		return resolver::getNoiseBiome;
	}

	public static net.minecraft.core.HolderLookup.Provider builtinRegistries() {
		return net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
	}

	@SuppressWarnings({"rawtypes", "unchecked"})
	public static RandomState randomState(net.minecraft.world.level.levelgen.NoiseGeneratorSettings settings,
			net.minecraft.core.HolderGetter reg, long seed) {
		return RandomState.create(reg, seed, settings);
	}

	private static java.lang.reflect.Field fluidPicker;

	/** Single-point height queries are cheap here (~0.4 ms), so the generator can sample far terrain densely. */
	public static final boolean CHEAP_POINTS = true;

	/** Top-down scan of a grid: first free y above the highest block that blocks motion (minY if none). */
	private static int[] scan(RandomState rs, net.minecraft.world.level.levelgen.NoiseGeneratorSettings settings,
							  net.minecraft.world.level.levelgen.Aquifer.FluidPicker picker, int minX, int minZ, int g, int step,
							  int lo, int hi, int stepY, int[] fallback) {
		int sy = (hi - lo) / stepY + 1;
		var vol = new net.minecraft.world.level.levelgen.densityfunction.DensityVolume(g, sy, g, minX, hi - (sy - 1) * stepY, minZ, step, stepY, step);
		int[] out = new int[g * g];
		try (var nc = new net.minecraft.world.level.levelgen.NoiseChunk(rs, null, settings, picker,
				net.minecraft.world.level.levelgen.blending.Blender.empty(), vol)) {
			var aquifer = nc.aquifer();
			var def = settings.defaultBlock();
			var fd = nc.cachingSamplers().get(settings.noiseRouter().finalDensity());
			try (var buf = fd.sampleVolume(vol)) {
				for (int z = 0; z < g; z++) {
					for (int x = 0; x < g; x++) {
						int h = fallback != null ? fallback[z * g + x] : settings.noiseSettings().minY();
						for (int y = sy - 1; y >= 0; y--) {
							int by = vol.blockY(y);
							var st = aquifer.computeSubstance(vol.blockX(x), by, vol.blockZ(z), buf.get(vol.indexUnchecked(x, y, z)));
							if (st == null) st = def;
							// OCEAN_FLOOR_WG rule; noise output is only stone, fluids and air, so this needs no (possibly unbound) tags.
							if (!st.isAir() && st.getFluidState().isEmpty()) {
								h = by + 1;
								break;
							}
						}
						out[z * g + x] = h;
					}
				}
			}
		}
		return out;
	}

	/**
	 * Surface heights (first free y above the highest motion-blocking block, as {@code getBaseHeight(OCEAN_FLOOR_WG)})
	 * for a g x g grid starting at (minX, minZ) with the given spacing, sampled with one batched noise evaluation.
	 * Vanilla's per-column query rebuilds the noise state for every column, which is ~50x slower.
	 * @return null if the generator is not noise based (then the caller falls back to per-column queries)
	 */
	public static int[] heights(net.minecraft.world.level.chunk.ChunkGenerator gen, RandomState rs,
								net.minecraft.world.level.LevelHeightAccessor level, int minX, int minZ, int g, int step) {
		if (!(gen instanceof net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator nb)) return null;
		if (step > 4 && g > 1) {
			// A noise volume costs about its whole area: at wide spacing a 9x9 grid 128 blocks apart took ~18 s,
			// while sampling each point on its own takes ~0.4 ms per point with identical results.
			int[] out = new int[g * g];
			for (int j = 0; j < g; j++) {
				for (int i = 0; i < g; i++) {
					int[] one = heights(gen, rs, level, minX + i * step, minZ + j * step, 1, 1);
					if (one == null) return null;
					out[j * g + i] = one[0];
				}
			}
			return out;
		}
		try {
			if (fluidPicker == null) {
				java.lang.reflect.Field f = net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator.class.getDeclaredField("globalFluidPicker");
				f.setAccessible(true);
				fluidPicker = f;
			}
			var settings = nb.generatorSettings().value();
			var ns = settings.noiseSettings().clampToHeightAccessor(level);
			if (ns.height() <= 0) return null;
			@SuppressWarnings("unchecked")
			var picker = ((java.util.function.Supplier<net.minecraft.world.level.levelgen.Aquifer.FluidPicker>) fluidPicker.get(nb)).get();
			int n = g * g, minY = ns.minY(), maxY = minY + ns.height() - 1;
			// Pass 1, every 8 blocks: finds the band the surface is in. Pass 2, every block, only inside that band.
			int[] coarse = scan(rs, settings, picker, minX, minZ, g, step, minY, maxY, 8, null);
			int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
			for (int c : coarse) {
				lo = Math.min(lo, c - 9);
				hi = Math.max(hi, c + 8);
			}
			lo = Math.max(lo, minY);
			hi = Math.min(hi, maxY);
			int[] out = hi < lo ? coarse : scan(rs, settings, picker, minX, minZ, g, step, lo, hi, 1, coarse);
			return out;
		} catch (Throwable t) {
			return null;
		}
	}
}
