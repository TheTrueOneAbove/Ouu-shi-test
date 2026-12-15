package dev.farview.v;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.RandomState;

/** Small API differences between game versions (26.2 variant). */
public final class Compat {
	private Compat() {}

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

	/** Batched height sampling is 26.3 only for now: null makes the caller use per-column queries. */
	public static int[] heights(net.minecraft.world.level.chunk.ChunkGenerator gen, RandomState rs,
								net.minecraft.world.level.LevelHeightAccessor level, int minX, int minZ, int g, int step) {
		return null;
	}
}
