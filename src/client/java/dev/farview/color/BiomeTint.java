package dev.farview.color;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;

/** Applies biome colours to a base colour from {@link BlockColors}. Pure functions, safe off-thread. */
public final class BiomeTint {
	private BiomeTint() {}

	/** Resolve the final RGB for a packed block info at a world position. */
	public static int color(int info, Holder<Biome> biome, int x, int z) {
		int rgb = BlockColors.rgb(info);
		int kind = BlockColors.tint(info);
		if (kind == BlockColors.TINT_NONE) return rgb;
		return BlockColors.multiply(rgb, tintColor(kind, biome, x, z));
	}

	/** Biome at a world column. */
	public interface Sampler { Holder<Biome> at(int x, int z); }

	/** Like {@link #color(int, Holder, int, int)}, but the tint is averaged over 3x3 points r blocks apart, so biome borders fade. */
	public static int color(int info, Sampler biomes, int x, int z, int r) {
		int rgb = BlockColors.rgb(info);
		int kind = BlockColors.tint(info);
		if (kind == BlockColors.TINT_NONE) return rgb;
		return BlockColors.multiply(rgb, blendTint(kind, biomes, x, z, r));
	}

	public static int blendTint(int kind, Sampler biomes, int x, int z, int r) {
		r = Math.max(1, r);
		int cr = 0, cg = 0, cb = 0;
		for (int dz = -r; dz <= r; dz += r)
			for (int dx = -r; dx <= r; dx += r) {
				int c = tintColor(kind, biomes.at(x + dx, z + dz), x + dx, z + dz);
				cr += c >> 16 & 0xFF; cg += c >> 8 & 0xFF; cb += c & 0xFF;
			}
		return (cr / 9) << 16 | (cg / 9) << 8 | cb / 9;
	}

	public static int tintColor(int kind, Holder<Biome> holder, int x, int z) {
		if (holder == null) {
			return switch (kind) {
				case BlockColors.TINT_WATER -> 0x3F76E4;
				case BlockColors.TINT_FOLIAGE -> 0x48B518;
				case BlockColors.TINT_DRY_FOLIAGE -> 0xA88754;
				default -> 0x79C05A;
			};
		}
		Biome b = holder.value();
		return switch (kind) {
			case BlockColors.TINT_GRASS -> b.getGrassColor(x, z);
			case BlockColors.TINT_FOLIAGE -> b.getFoliageColor();
			case BlockColors.TINT_DRY_FOLIAGE -> b.getDryFoliageColor();
			case BlockColors.TINT_WATER -> b.getWaterColor();
			default -> 0xFFFFFF;
		} & 0xFFFFFF;
	}
}
