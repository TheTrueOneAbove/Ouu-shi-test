package dev.farview.color;

import dev.farview.FarView;
import dev.farview.core.Seg;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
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

	public record Table(int[] info, byte[] emission, short[] tex) {
		/** Texture (block appearance) id for {@link Seg}: 0 = none. */
		public int tex(BlockState state) {
			int id = Block.getId(state);
			return id >= 0 && id < tex.length ? tex[id] : 0;
		}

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
		Object models = mc.getModelManager().getMissingModel();
		if (models == null || (models == builtFor && table != null)) return;
		long t0 = System.nanoTime();
		table = build(mc, models);
		builtFor = models;
		FarView.LOG.info("Built LOD colour table for {} block states in {} ms", table.info.length, (System.nanoTime() - t0) / 1_000_000);
		FarView.onColorsRebuilt();
	}

	private static Table build(Minecraft mc, Object models) {
		int n = Block.BLOCK_STATE_REGISTRY.size();
		int[] info = new int[n];
		byte[] emission = new byte[n];
		short[] tex = new short[n];
		int[] sprites = new int[SPRITE_TABLE_W * SPRITE_TABLE_H];
		Map<TextureAtlasSprite, Integer> spriteAvg = new HashMap<>();
		buildAppearances(mc, models, sprites, spriteAvg);
		int waterApp = appearanceOf(Blocks.WATER);
		waterSprite = blockSprite(mc, "block/water_still");
		lavaSprite = blockSprite(mc, "block/lava_still");
		net.minecraft.client.color.block.BlockColors blockColors = mc.getBlockColors();
		RandomSource random = RandomSource.create(42L);

		for (int id = 0; id < n; id++) {
			BlockState state = Block.BLOCK_STATE_REGISTRY.byId(id);
			if (state == null) continue;
			try {
				emission[id] = (byte) Math.min(15, state.getLightEmission());
				info[id] = classify(mc, state, blockColors, random, spriteAvg);
				if (renderable(info[id]) && !isGlowEmitter(state, state.getBlock())) tex[id] = (short) (material(info[id]) == Seg.MAT_WATER ? waterApp : appearanceOf(state.getBlock()));
			} catch (Throwable t) {
				info[id] = 0;
			}
		}
		for (NativeImage ni : IMAGES.values()) ni.close();
		IMAGES.clear();
		spriteTable = sprites;
		spriteTableVersion++;
		return new Table(info, emission, tex);
	}

	// ------------------------------------------------------------------------------------------------
	// Block textures for LODs
	// ------------------------------------------------------------------------------------------------

	/**
	 * GPU lookup table, one column per block appearance id, ARGB texels:
	 * rows 0/1 top sprite UV min/max, 2/3 side, 4/5 bottom (16-bit u and v packed as R+G, B+A),
	 * rows 6/7/8 average colour of the top/side/bottom sprite with A = 255 when that face is biome tinted.
	 */
	public static final int SPRITE_TABLE_W = Seg.MAX_TEX + 1, SPRITE_TABLE_H = 9;
	public static volatile int[] spriteTable;
	public static volatile int spriteTableVersion;

	/**
	 * Appearance id of a block: its registry id + 1, so ids stored in LOD files stay valid between sessions
	 * with the same mods (see {@link #paletteHash}). 0 when it does not fit.
	 */
	public static int appearanceOf(Block block) {
		int id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getId(block) + 1;
		return id > 0 && id <= Seg.MAX_TEX ? id : 0;
	}

	/** Leave fences, bamboo, panes and other thin or detailed blocks out of LODs (the real blocks draw up close). */
	public static volatile boolean skipThin = true;

	/** Force the colour table to be rebuilt (the thin-block setting changed). */
	public static void invalidate() {
		builtFor = null;
	}

	/** Show thin light sources (torches, lanterns...) as glowing blocks. */
	public static volatile boolean glowEmitters = true;

	/** A thin block that gives off real light and so should still show up from far away. */
	public static boolean isGlowEmitter(BlockState state, Block block) {
		return glowEmitters && skipThin && state.getLightEmission() >= 7 && isThin(state, block);
	}

	/** Blocks that look wrong as a solid LOD cube: thin, perforated or tiny. */
	public static boolean isThin(BlockState state, Block block) {
		return state.is(BlockTags.FENCES) || state.is(BlockTags.FENCE_GATES) || state.is(BlockTags.WALLS)
			|| block instanceof net.minecraft.world.level.block.BambooStalkBlock
			|| block instanceof net.minecraft.world.level.block.BambooSaplingBlock
			|| block instanceof net.minecraft.world.level.block.IronBarsBlock
			|| block instanceof net.minecraft.world.level.block.LadderBlock
			|| block instanceof net.minecraft.world.level.block.ChainBlock
			|| block instanceof net.minecraft.world.level.block.LanternBlock
			|| block instanceof net.minecraft.world.level.block.TorchBlock
			|| block instanceof net.minecraft.world.level.block.WallTorchBlock
			|| block instanceof net.minecraft.world.level.block.EndRodBlock
			|| block instanceof net.minecraft.world.level.block.LightningRodBlock
			|| block instanceof net.minecraft.world.level.block.ScaffoldingBlock
			|| block instanceof net.minecraft.world.level.block.WebBlock
			|| block instanceof net.minecraft.world.level.block.VineBlock
			|| block instanceof net.minecraft.world.level.block.PointedDripstoneBlock
			|| block instanceof net.minecraft.world.level.block.CandleBlock
			|| block instanceof net.minecraft.world.level.block.FlowerBlock
			|| block instanceof net.minecraft.world.level.block.FlowerPotBlock
			|| block instanceof net.minecraft.world.level.block.SaplingBlock
			|| state.is(BlockTags.ALL_SIGNS) || state.is(BlockTags.ALL_HANGING_SIGNS) || state.is(BlockTags.BANNERS)
			|| state.is(BlockTags.RAILS) || state.is(BlockTags.DOORS) || state.is(BlockTags.TRAPDOORS)
			|| state.is(BlockTags.BUTTONS) || state.is(BlockTags.PRESSURE_PLATES) || state.is(BlockTags.CAMPFIRES)
			|| state.is(BlockTags.CORAL_PLANTS) || state.is(BlockTags.WALL_CORALS) || state.is(BlockTags.CLIMBABLE);
	}

	/** Changes whenever the block registry (and therefore appearance ids) changes. */
	public static long paletteHash() {
		// +20 is what the old hash added for the default toggles: keeps existing saved LODs valid.
		long h = 1125899906842597L + 20;
		for (Block b : net.minecraft.core.registries.BuiltInRegistries.BLOCK) {
			h = h * 31 + net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(b).toString().hashCode();
		}
		return h;
	}

	private static void buildAppearances(Minecraft mc, Object models, int[] out, Map<TextureAtlasSprite, Integer> spriteAvg) {
		RandomSource random = RandomSource.create(42L);
		Direction[] faces = {Direction.UP, Direction.NORTH, Direction.DOWN};
		for (Block block : net.minecraft.core.registries.BuiltInRegistries.BLOCK) {
			int app = appearanceOf(block);
			if (app == 0) continue;
			try {
				BlockState state = block.defaultBlockState();
				TextureAtlasSprite[] sp = new TextureAtlasSprite[3];
				boolean[] tinted = new boolean[3];
				if (block == Blocks.WATER || block == Blocks.LAVA) {
					TextureAtlasSprite fluid = block == Blocks.WATER ? waterSprite : lavaSprite;
					sp[0] = sp[1] = sp[2] = fluid;
					tinted[0] = tinted[1] = tinted[2] = block == Blocks.WATER;
				} else {
					BakedModel model = mc.getBlockRenderer().getBlockModel(state);
					for (int f = 0; f < 3; f++) {
						outer:
						for (Direction dir : new Direction[]{faces[f], null, f == 1 ? Direction.EAST : Direction.NORTH}) {
							random.setSeed(42L);
							List<BakedQuad> quads = model.getQuads(state, dir, random);
							if (!quads.isEmpty()) {
								BakedQuad q = quads.get(0);
								sp[f] = q.getSprite();
								tinted[f] = q.getTintIndex() >= 0;
								break outer;
							}
						}
						if (sp[f] == null) sp[f] = model.getParticleIcon();
					}
				}
				for (int f = 0; f < 3; f++) {
					TextureAtlasSprite s = sp[f];
					out[(2 * f) * SPRITE_TABLE_W + app] = packUv(s.getU0(), s.getV0());
					out[(2 * f + 1) * SPRITE_TABLE_W + app] = packUv(s.getU1(), s.getV1());
					int avg = spriteAvg.computeIfAbsent(s, BlockColors::averageColor);
					out[(6 + f) * SPRITE_TABLE_W + app] = (tinted[f] ? 0xFF000000 : 0) | (avg & 0xFFFFFF);
				}
			} catch (Throwable t) {
				// No texture for this block: it is drawn with its flat colour.
				for (int row = 0; row < SPRITE_TABLE_H; row++) out[row * SPRITE_TABLE_W + app] = 0;
			}
		}
	}

	/** u and v as 16-bit fixed point, as one ARGB texel (R,G = u low/high byte; B,A = v low/high byte). */
	private static int packUv(float u, float v) {
		int iu = net.minecraft.util.Mth.clamp(Math.round(u * 65535f), 0, 65535), iv = net.minecraft.util.Mth.clamp(Math.round(v * 65535f), 0, 65535);
		int r = iu & 0xFF, g = iu >>> 8, b = iv & 0xFF, a = iv >>> 8;
		return a << 24 | r << 16 | g << 8 | b;
	}

	private static int classify(Minecraft mc, BlockState state, net.minecraft.client.color.block.BlockColors blockColors,
								RandomSource random, Map<TextureAtlasSprite, Integer> spriteAvg) {
		if (state.isAir()) return 0;
		FluidState fluid = state.getFluidState();
		Block block = state.getBlock();
		boolean thin = skipThin && isThin(state, block);
		if (thin && !fluid.is(FluidTags.WATER)) {
			// Torches, lanterns, campfires, candles...: drawn as a small glowing block so they stay visible from afar.
			if (isGlowEmitter(state, block)) {
				String path = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block).getPath();
				return (path.contains("soul") ? 0x5FE0F0 : 0xFFB84A) | (TINT_NONE << 24) | (Seg.MAT_SOLID << 27) | RENDERABLE;
			}
			return 0;
		}

		int material;
		boolean renderable;
		if (fluid.is(FluidTags.WATER) && (block == Blocks.WATER || thin || !state.isSolid())) {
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
			TextureAtlasSprite ws = waterSprite;
			rgb = spriteAvg.computeIfAbsent(ws, BlockColors::averageColor);
			waterTextureAlpha = averageAlpha(ws);
			tint = TINT_WATER;
		} else if (material == Seg.MAT_LAVA) {
			rgb = 0xD4600E;
		} else {
			// Prefer the texture of the upward face: it's what you see most of from far away.
			TextureAtlasSprite sprite = null;
			int tintIndex = -1;
			BakedModel model = mc.getBlockRenderer().getBlockModel(state);
			outer:
			for (Direction dir : new Direction[]{Direction.UP, null, Direction.NORTH}) {
				random.setSeed(42L);
				List<BakedQuad> quads = model.getQuads(state, dir, random);
				if (!quads.isEmpty()) {
					BakedQuad q = quads.get(0);
					sprite = q.getSprite();
					tintIndex = q.getTintIndex();
					break outer;
				}
			}
			if (sprite == null) sprite = model.getParticleIcon();
			rgb = spriteAvg.computeIfAbsent(sprite, BlockColors::averageColor);

			if (tintIndex >= 0) {
				tint = tintKind(state);
				if (tint == TINT_NONE) {
					int c = blockColors.getColor(state, null, null, tintIndex);
					if (c != -1) rgb = multiply(rgb, c);
				}
			}
		}
		if (material == Seg.MAT_LEAVES && tint == TINT_NONE && rgb == 0) rgb = 0x3A6B26;
		return (rgb & 0xFFFFFF) | (tint << 24) | (material << 27) | RENDERABLE;
	}

	private static final Set<Block> GRASS_TINTED = Set.of(
		Blocks.GRASS_BLOCK, Blocks.GRASS, Blocks.TALL_GRASS, Blocks.FERN, Blocks.LARGE_FERN, Blocks.SUGAR_CANE
	);
	private static final Set<Block> FOLIAGE_TINTED = Set.of(
		Blocks.OAK_LEAVES, Blocks.JUNGLE_LEAVES, Blocks.ACACIA_LEAVES, Blocks.DARK_OAK_LEAVES, Blocks.MANGROVE_LEAVES, Blocks.VINE
	);

	private static int tintKind(BlockState state) {
		Block b = state.getBlock();
		if (GRASS_TINTED.contains(b)) return TINT_GRASS;
		if (FOLIAGE_TINTED.contains(b)) return TINT_FOLIAGE;
		if (b == Blocks.WATER || b == Blocks.WATER_CAULDRON || b == Blocks.BUBBLE_COLUMN) return TINT_WATER;
		return TINT_NONE;
	}

	/** Average opacity of the vanilla water texture (0..1), measured when the colour table is built. */
	public static volatile float waterTextureAlpha = 0.73f;

	private static float averageAlpha(TextureAtlasSprite sprite) {
		try {
			SpriteContents contents = sprite.contents();
			NativeImage img = image(contents);
			int w = contents.width(), h = Math.min(contents.height(), w); // first animation frame
			long sum = 0, n = 0;
			for (int y = 0; y < h; y++) {
				for (int x = 0; x < w; x++) {
					sum += (img.getPixelRGBA(x, y) >>> 24) & 0xFF;
					n++;
				}
			}
			return n == 0 ? 0.73f : net.minecraft.util.Mth.clamp(sum / (255f * n), 0.2f, 1f);
		} catch (Throwable t) {
			return 0.73f;
		}
	}

	private static int averageColor(TextureAtlasSprite sprite) {
		try {
			SpriteContents contents = sprite.contents();
			NativeImage img = image(contents);
			int w = contents.width(), h = contents.height();
			long r = 0, g = 0, b = 0, n = 0;
			int stepX = Math.max(1, w / 16), stepY = Math.max(1, h / 16);
			for (int y = 0; y < h; y += stepY) {
				for (int x = 0; x < w; x += stepX) {
					int c = img.getPixelRGBA(x, y); // ABGR
					int a = (c >>> 24) & 0xFF;
					if (a < 16) continue;
					r += (c & 0xFF) * (long) a;
					g += ((c >>> 8) & 0xFF) * (long) a;
					b += ((c >>> 16) & 0xFF) * (long) a;
					n += a;
				}
			}
			if (n == 0) return 0x7F7F7F;
			return (int) (r / n) << 16 | (int) (g / n) << 8 | (int) (b / n);
		} catch (Throwable t) {
			return 0x7F7F7F;
		}
	}

	private static TextureAtlasSprite waterSprite, lavaSprite;

	private static TextureAtlasSprite blockSprite(Minecraft mc, String path) {
		return mc.getTextureAtlas(net.minecraft.world.inventory.InventoryMenu.BLOCK_ATLAS).apply(new ResourceLocation(path));
	}

	private static final Map<ResourceLocation, NativeImage> IMAGES = new HashMap<>();

	/** The sprite's source texture, read straight from the resource packs (the game keeps its own copy private). */
	private static NativeImage image(SpriteContents contents) throws java.io.IOException {
		ResourceLocation name = contents.name();
		NativeImage img = IMAGES.get(name);
		if (img == null) {
			ResourceLocation file = new ResourceLocation(name.getNamespace(), "textures/" + name.getPath() + ".png");
			try (java.io.InputStream in = Minecraft.getInstance().getResourceManager().open(file)) {
				img = NativeImage.read(in);
			}
			IMAGES.put(name, img);
		}
		return img;
	}

	public static int multiply(int rgb, int tint) {
		int r = ((rgb >>> 16) & 0xFF) * ((tint >>> 16) & 0xFF) / 255;
		int g = ((rgb >>> 8) & 0xFF) * ((tint >>> 8) & 0xFF) / 255;
		int b = (rgb & 0xFF) * (tint & 0xFF) / 255;
		return r << 16 | g << 8 | b;
	}
}
