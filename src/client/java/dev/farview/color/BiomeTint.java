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
