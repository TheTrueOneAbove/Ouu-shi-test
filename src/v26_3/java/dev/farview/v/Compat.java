package dev.farview.v;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.levelgen.RandomState;

/** Small API differences between game versions (26.3 variant). */
public final class Compat {
	private Compat() {}

	public interface BiomeSampler {
		Holder<Biome> get(int qx, int qy, int qz);
	}

	public static BiomeSampler biomeSampler(net.minecraft.world.level.chunk.ChunkGenerator generator, RandomState random) {
		BiomeResolver resolver = generator.getBiomeSource().createUncachedResolver(random);
		return resolver::getNoiseBiome;
	}
}
