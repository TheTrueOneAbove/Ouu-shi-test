package dev.farview.color;

import dev.farview.FarView;
import dev.farview.core.Seg;
import dev.farview.mixin.SpriteContentsAccessor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

/**
 * Per-block-state LOD appearance, built once per resource reload on the render thread and then read
 * lock-free by worker threads.
 *
 * <p>Packed int: bits 0-23 RGB, 24-26 tint kind, 27-29 material, 30 = renderable.
 * A separate byte array holds light emission.
 */
public final class BlockColors {
	public static final int TINT_NONE = 0, TINT_GRASS = 1, TINT_FOLIAGE = 2, TINT_WATER = 3, TINT_DRY_FOLIAGE = 4;
	private static final int RENDERABLE = 1 << 30;

	private static volatile Table table;
	private static Object builtFor;

	private BlockColors() {}

	public record Table(int[] info, byte[] emission) {
		public int info(BlockState state) {
			int id = Block.getId(state);
			return id >= 0 && id < info.length ? info[id] : 0;
		}

		public int emission(BlockState state) {
			int id = Block.getId(state);
			return id >= 0 && id < emission.length ? emission[id] : 0;
		}
	}

	public static Table table() {
		return table;
	}

	public static boolean renderable(int info) { return (info & RENDERABLE) != 0; }
	public static int rgb(int info) { return info & 0xFFFFFF; }
	public static int tint(int info) { return (info >>> 24) & 7; }
	public static int material(int info) { return (info >>> 27) & 7; }

	/** Render thread: rebuild if the block models were reloaded. Cheap identity check otherwise. */
	public static void ensureBuilt() {
		Minecraft mc = Minecraft.getInstance();
		BlockStateModelSet models = mc.getModelManager().getBlockStateModelSet();
		if (models == null || (models == builtFor && table != null)) return;
		long t0 = System.nanoTime();
		table = build(mc, models);
		builtFor = models;
		FarView.LOG.info("Built LOD colour table for {} block states in {} ms", table.info.length, (System.nanoTime() - t0) / 1_000_000);
		FarView.onColorsRebuilt();
	}

	private static Table build(Minecraft mc, BlockStateModelSet models) {
		int n = Block.BLOCK_STATE_REGISTRY.size();
		int[] info = new int[n];
		byte[] emission = new byte[n];
		Map<TextureAtlasSprite, Integer> spriteAvg = new HashMap<>();
		net.minecraft.client.color.block.BlockColors blockColors = mc.getBlockColors();
		RandomSource random = RandomSource.create(42L);
		List<BlockStateModelPart> parts = new ArrayList<>();

		for (int id = 0; id < n; id++) {
			BlockState state = Block.BLOCK_STATE_REGISTRY.byId(id);
			if (state == null) continue;
			try {
				emission[id] = (byte) Math.min(15, state.getLightEmission());
				info[id] = classify(state, models, blockColors, random, parts, spriteAvg);
			} catch (Throwable t) {
				info[id] = 0;
			}
		}
		return new Table(info, emission);
	}

	private static int classify(BlockState state, BlockStateModelSet models, net.minecraft.client.color.block.BlockColors blockColors,
								RandomSource random, List<BlockStateModelPart> parts, Map<TextureAtlasSprite, Integer> spriteAvg) {
		if (state.isAir()) return 0;
		FluidState fluid = state.getFluidState();
		Block block = state.getBlock();

		int material;
		boolean renderable;
		if (fluid.is(FluidTags.WATER) && (block == Blocks.WATER || !state.isSolid())) {
			// Water and waterlogged plants (kelp, seagrass) all read as water from afar.
			material = Seg.MAT_WATER;
			renderable = true;
		} else if (fluid.is(FluidTags.LAVA)) {
			material = Seg.MAT_LAVA;
			renderable = true;
		} else if (state.is(BlockTags.LEAVES)) {
			material = Seg.MAT_LEAVES;
			renderable = true;
		} else {
			material = Seg.MAT_SOLID;
			renderable = state.isSolid() || block == Blocks.SNOW || block == Blocks.POWDER_SNOW;
		}
		if (!renderable) return 0;

		int rgb;
		int tint = TINT_NONE;
		if (material == Seg.MAT_WATER) {
			// Like vanilla: the (greyish) water texture times the biome water colour, and the texture's own
			// transparency, so LOD water matches the real water next to it.
			TextureAtlasSprite ws = models.getParticleMaterial(Blocks.WATER.defaultBlockState()).sprite();
			rgb = spriteAvg.computeIfAbsent(ws, BlockColors::averageColor);
			waterTextureAlpha = averageAlpha(ws);
			tint = TINT_WATER;
		} else if (material == Seg.MAT_LAVA) {
			rgb = 0xD4600E;
		} else {
			// Prefer the texture of the upward face: it's what you see most of from far away.
			TextureAtlasSprite sprite = null;
			int tintIndex = -1;
			parts.clear();
			BlockStateModel model = models.get(state);
			if (model != null) {
				random.setSeed(42L);
				model.collectParts(random, parts);
				outer:
				for (Direction dir : new Direction[]{Direction.UP, null, Direction.NORTH}) {
					for (BlockStateModelPart part : parts) {
						List<BakedQuad> quads = part.getQuads(dir);
						if (!quads.isEmpty()) {
							BakedQuad q = quads.getFirst();
							sprite = q.materialInfo().sprite();
							tintIndex = q.materialInfo().tintIndex();
							break outer;
						}
					}
				}
			}
			if (sprite == null) sprite = models.getParticleMaterial(state).sprite();
			rgb = spriteAvg.computeIfAbsent(sprite, BlockColors::averageColor);

			if (tintIndex >= 0) {
				BlockTintSource src = blockColors.getTintSource(state, tintIndex);
				if (src != null) {
					tint = tintKind(state);
					if (tint == TINT_NONE) rgb = multiply(rgb, src.color(state));
				}
			}
		}
		if (material == Seg.MAT_LEAVES && tint == TINT_NONE && rgb == 0) rgb = 0x3A6B26;
		return (rgb & 0xFFFFFF) | (tint << 24) | (material << 27) | RENDERABLE;
	}

	private static final Set<Block> GRASS_TINTED = Set.of(
		Blocks.GRASS_BLOCK, Blocks.SHORT_GRASS, Blocks.TALL_GRASS, Blocks.FERN, Blocks.LARGE_FERN, Blocks.BUSH, Blocks.SUGAR_CANE
	);
	private static final Set<Block> FOLIAGE_TINTED = Set.of(
		Blocks.OAK_LEAVES, Blocks.JUNGLE_LEAVES, Blocks.ACACIA_LEAVES, Blocks.DARK_OAK_LEAVES, Blocks.MANGROVE_LEAVES, Blocks.VINE
	);

	private static int tintKind(BlockState state) {
		Block b = state.getBlock();
		if (GRASS_TINTED.contains(b)) return TINT_GRASS;
		if (FOLIAGE_TINTED.contains(b)) return TINT_FOLIAGE;
		if (b == Blocks.LEAF_LITTER) return TINT_DRY_FOLIAGE;
		if (b == Blocks.WATER || b == Blocks.WATER_CAULDRON || b == Blocks.BUBBLE_COLUMN) return TINT_WATER;
		return TINT_NONE;
	}

	/** Average opacity of the vanilla water texture (0..1), measured when the colour table is built. */
	public static volatile float waterTextureAlpha = 0.73f;

	private static float averageAlpha(TextureAtlasSprite sprite) {
		try {
			SpriteContents contents = sprite.contents();
			NativeImage img = ((SpriteContentsAccessor) contents).farview$originalImage();
			int w = contents.width(), h = Math.min(contents.height(), w); // first animation frame
			long sum = 0, n = 0;
			for (int y = 0; y < h; y++) {
				for (int x = 0; x < w; x++) {
					sum += (img.getPixel(x, y) >>> 24) & 0xFF;
					n++;
				}
			}
			return n == 0 ? 0.73f : Math.clamp(sum / (255f * n), 0.2f, 1f);
		} catch (Throwable t) {
			return 0.73f;
		}
	}

	private static int averageColor(TextureAtlasSprite sprite) {
		try {
			SpriteContents contents = sprite.contents();
			NativeImage img = ((SpriteContentsAccessor) contents).farview$originalImage();
			int w = contents.width(), h = contents.height();
			long r = 0, g = 0, b = 0, n = 0;
			int stepX = Math.max(1, w / 16), stepY = Math.max(1, h / 16);
			for (int y = 0; y < h; y += stepY) {
				for (int x = 0; x < w; x += stepX) {
					int c = img.getPixel(x, y); // ARGB
					int a = (c >>> 24) & 0xFF;
					if (a < 16) continue;
					r += ((c >>> 16) & 0xFF) * (long) a;
					g += ((c >>> 8) & 0xFF) * (long) a;
					b += (c & 0xFF) * (long) a;
					n += a;
				}
			}
			if (n == 0) return 0x7F7F7F;
			return (int) (r / n) << 16 | (int) (g / n) << 8 | (int) (b / n);
		} catch (Throwable t) {
			return 0x7F7F7F;
		}
	}

	public static int multiply(int rgb, int tint) {
		int r = ((rgb >>> 16) & 0xFF) * ((tint >>> 16) & 0xFF) / 255;
		int g = ((rgb >>> 8) & 0xFF) * ((tint >>> 8) & 0xFF) / 255;
		int b = (rgb & 0xFF) * (tint & 0xFF) / 255;
		return r << 16 | g << 8 | b;
	}
}
