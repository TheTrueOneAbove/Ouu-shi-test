package dev.farview.v;

import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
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

	public static BiomeSampler biomeSampler(ServerLevel level, RandomState random) {
		BiomeSource source = level.getChunkSource().getGenerator().getBiomeSource();
		Climate.Sampler sampler = random.sampler();
		return (x, y, z) -> source.getNoiseBiome(x, y, z, sampler);
	}
}
