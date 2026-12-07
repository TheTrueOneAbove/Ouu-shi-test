package dev.farview.gen;

import dev.farview.color.BiomeTint;
import dev.farview.color.BlockColors;
import dev.farview.core.Columns;
import dev.farview.core.NodeData;
import dev.farview.core.NodeKey;
import dev.farview.core.Seg;
import dev.farview.v.Compat;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * "Superfast" LOD generator. Instead of generating chunks, it asks the world generator only for the terrain
 * height on a sparse grid (cost per node is the same at every LOD level, so far-away terrain is as cheap as
 * nearby terrain), interpolates between samples, and dresses the surface using the biome. Real chunk data
 * replaces generated columns as soon as the player gets close.
 */
public final class FastGenerator {
	private final ServerLevel level;
	private final ChunkGenerator generator;
	private final RandomState random;
	private final int seaLevel;
	private final int minY;
	private final boolean ceiling;
	private final BlockState defaultBlock;
	private final BlockState defaultFluid;
	private final long seed;

	private FastGenerator(ServerLevel level) {
		this.level = level;
		this.generator = level.getChunkSource().getGenerator();
		this.random = level.getChunkSource().randomState();
		this.seaLevel = generator.getSeaLevel();
		this.minY = level.getMinY();
		this.ceiling = level.dimensionType().hasCeiling();
		if (generator instanceof NoiseBasedChunkGenerator nb) {
			this.defaultBlock = nb.generatorSettings().value().defaultBlock();
			this.defaultFluid = nb.generatorSettings().value().defaultFluid();
		} else {
			this.defaultBlock = Blocks.STONE.defaultBlockState();
			this.defaultFluid = Blocks.WATER.defaultBlockState();
		}
		this.seed = level.getSeed();
	}

	/** @return a generator for the dimension, or null when no integrated server is available (multiplayer). */
	public static FastGenerator create(net.minecraft.server.MinecraftServer server, ResourceKey<Level> dim) {
		if (server == null) return null;
		ServerLevel sl = server.getLevel(dim);
		return sl == null ? null : new FastGenerator(sl);
	}

	/**
	 * Fill every unknown column of the node. Columns already known (e.g. real chunk data) are left alone.
	 * @param stepCols sample spacing in columns (2 or 4); heights are interpolated in between
	 */
	public NodeData.Builder generate(int lvl, int nx, int nz, NodeData existing, BlockColors.Table table,
									 boolean trees, int maxSegs, int stepCols) {
		int s = 1 << lvl;
		int span = NodeKey.span(lvl);
		int baseX = nx * span, baseZ = nz * span;
		int k = ceiling ? Math.max(stepCols, 4) : (lvl <= 1 ? Math.min(stepCols, 2) : stepCols);
		int g = 32 / k + 1;
		Compat.BiomeSampler biomes = Compat.biomeSampler(level, random);

		NodeData.Builder b = existing.edit();
		if (ceiling) {
			generateColumns(b, existing, baseX, baseZ, s, k, g, biomes, table, maxSegs);
			return b;
		}

		int[] h = new int[g * g];
		@SuppressWarnings("unchecked")
		Holder<Biome>[] bio = new Holder[g * g];
		for (int j = 0; j < g; j++) {
			for (int i = 0; i < g; i++) {
				int wx = baseX + i * k * s + (s >> 1);
				int wz = baseZ + j * k * s + (s >> 1);
				int hh = generator.getBaseHeight(wx, wz, Heightmap.Types.OCEAN_FLOOR_WG, level, random);
				h[j * g + i] = hh;
				bio[j * g + i] = biomes.get(wx >> 2, Math.max(hh, seaLevel) >> 2, wz >> 2);
			}
		}

		for (int cz = 0; cz < 32; cz++) {
			for (int cx = 0; cx < 32; cx++) {
				int col = NodeData.idx(cx, cz);
				if (existing.known(col)) continue;
				int i0 = cx / k, j0 = cz / k;
				float fx = (cx % k) / (float) k, fz = (cz % k) / (float) k;
				int i1 = Math.min(i0 + 1, g - 1), j1 = Math.min(j0 + 1, g - 1);
				float h00 = h[j0 * g + i0], h10 = h[j0 * g + i1], h01 = h[j1 * g + i0], h11 = h[j1 * g + i1];
				float hf = (h00 * (1 - fx) + h10 * fx) * (1 - fz) + (h01 * (1 - fx) + h11 * fx) * fz;
				int top = Math.round(hf) - 1;
				float slope = Math.max(Math.max(Math.abs(h00 - h10), Math.abs(h00 - h01)), Math.max(Math.abs(h11 - h10), Math.abs(h11 - h01))) / (k * s);
				Holder<Biome> biome = bio[(fz < 0.5f ? j0 : j1) * g + (fx < 0.5f ? i0 : i1)];
				int wx = baseX + cx * s + (s >> 1), wz = baseZ + cz * s + (s >> 1);
				long[] segs = column(top, slope, biome, wx, wz, table, trees, s);
				b.set(col, Columns.limit(segs, maxSegs), NodeData.KNOWN);
			}
		}
		return b;
	}

	private long[] column(int top, float slope, Holder<Biome> biome, int wx, int wz, BlockColors.Table table, boolean trees, int s) {
		if (top < minY) return new long[0];
		long[] out = new long[4];
		int n = 0;
		boolean underwater = top < seaLevel - 1 && !defaultFluid.isAir();

		BlockState cap, body;
		if (underwater) {
			cap = biome != null && biome.is(BiomeTags.IS_DEEP_OCEAN) ? Blocks.GRAVEL.defaultBlockState() : Blocks.SAND.defaultBlockState();
			if (slope > 1.5f) cap = defaultBlock;
			body = defaultBlock;
		} else {
			BlockState[] cb = surface(biome, top, slope, wx, wz);
			cap = cb[0];
			body = cb[1];
		}

		int capRgb = color(cap, table, biome, wx, wz);
		int bodyRgb = color(body, table, biome, wx, wz);

		if (underwater) {
			int water = color(defaultFluid, table, biome, wx, wz);
			out[n++] = Seg.make(seaLevel - 1, top + 1, water, 15, fluidLight(), matOf(defaultFluid, table), false, fluidTex(table));
		} else if (trees && slope < 1.0f) {
			long tree = tree(biome, top, wx, wz, table, s);
			if (tree != 0) out[n++] = tree;
		}
		boolean lit = n == 0;
		// Under water, sky light fades one level per block of depth, as in vanilla, so deep sea floors are
		// dark and the water above them looks deep blue like the real ocean next to it.
		int sky = underwater ? Math.max(0, 15 - (seaLevel - 1 - top)) : (lit ? 15 : 12);
		int capTex = table.tex(cap), bodyTex = table.tex(body);
		if ((capRgb != bodyRgb || capTex != bodyTex) && top > minY) {
			out[n++] = Seg.make(top, top, capRgb, sky, 0, Seg.MAT_SOLID, true, capTex);
			out[n++] = Seg.make(top - 1, minY, bodyRgb, sky, 0, Seg.MAT_SOLID, false, bodyTex);
		} else {
			out[n++] = Seg.make(top, minY, capRgb, sky, 0, Seg.MAT_SOLID, false, capTex);
		}
		return java.util.Arrays.copyOf(out, n);
	}

	private int fluidTex(BlockColors.Table table) {
		int t = table.tex(defaultFluid);
		return t != 0 ? t : (defaultFluid.getFluidState().isEmpty() ? 0 : BlockColors.appearanceOf(net.minecraft.world.level.block.Blocks.WATER));
	}

	private int fluidLight() {
		return defaultFluid.getLightEmission();
	}

	private static int matOf(BlockState state, BlockColors.Table table) {
		int info = table.info(state);
		return BlockColors.renderable(info) ? BlockColors.material(info) : Seg.MAT_WATER;
	}

	private BlockState[] surface(Holder<Biome> biome, int top, float slope, int wx, int wz) {
		BlockState stone = defaultBlock;
		if (biome == null) return new BlockState[]{Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState()};
		boolean snowy = biome.value().coldEnoughToSnow(new BlockPos(wx, top + 1, wz), seaLevel);
		if (biome.is(BiomeTags.IS_NETHER) || biome.is(BiomeTags.IS_END)) {
			return new BlockState[]{stone, stone};
		}
		if (slope > 1.4f) {
			return new BlockState[]{snowy && slope < 2.5f ? Blocks.SNOW_BLOCK.defaultBlockState() : stone, stone};
		}
		String path = biome.unwrapKey().map(k -> k.identifier().getPath()).orElse("");
		if (biome.is(BiomeTags.IS_BADLANDS)) {
			return new BlockState[]{slope > 0.6f ? Blocks.TERRACOTTA.defaultBlockState() : Blocks.RED_SAND.defaultBlockState(), Blocks.DYED_TERRACOTTA.orange().defaultBlockState()};
		}
		if (path.contains("desert")) {
			return new BlockState[]{Blocks.SAND.defaultBlockState(), Blocks.SANDSTONE.defaultBlockState()};
		}
		if (biome.is(BiomeTags.IS_BEACH) || (top <= seaLevel + 1 && top >= seaLevel - 2 && !path.contains("swamp") && !path.contains("mangrove"))) {
			BlockState sand = path.contains("stony") ? stone : Blocks.SAND.defaultBlockState();
			return new BlockState[]{snowy ? Blocks.SNOW_BLOCK.defaultBlockState() : sand, sand};
		}
		if (path.contains("mushroom")) {
			return new BlockState[]{Blocks.MYCELIUM.defaultBlockState(), Blocks.DIRT.defaultBlockState()};
		}
		if (path.contains("peaks") || path.contains("frozen") || path.contains("ice_spikes") || (snowy && path.contains("slopes"))) {
			return new BlockState[]{snowy ? Blocks.SNOW_BLOCK.defaultBlockState() : stone, stone};
		}
		if (snowy) {
			return new BlockState[]{Blocks.SNOW_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState()};
		}
		if (path.contains("old_growth") && biome.is(BiomeTags.IS_TAIGA)) {
			return new BlockState[]{Blocks.PODZOL.defaultBlockState(), Blocks.DIRT.defaultBlockState()};
		}
		if (path.contains("stony") || path.contains("windswept_gravelly")) {
			return new BlockState[]{stone, stone};
		}
		return new BlockState[]{Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState()};
	}

	/** A simplified tree canopy segment sitting on the ground, or 0 for none. */
	private long tree(Holder<Biome> biome, int top, int wx, int wz, BlockColors.Table table, int s) {
		if (biome == null || top < seaLevel) return 0;
		String path = biome.unwrapKey().map(k -> k.identifier().getPath()).orElse("");
		float density;
		BlockState leaves;
		int minH = 4, maxH = 7;
		if (biome.is(BiomeTags.IS_JUNGLE)) { density = path.contains("sparse") ? 0.35f : 0.8f; leaves = Blocks.JUNGLE_LEAVES.defaultBlockState(); minH = 7; maxH = 14; }
		else if (path.contains("dark_forest") || path.contains("pale_garden")) { density = 0.9f; leaves = path.contains("pale") ? Blocks.PALE_OAK_LEAVES.defaultBlockState() : Blocks.DARK_OAK_LEAVES.defaultBlockState(); minH = 5; maxH = 8; }
		else if (path.contains("cherry")) { density = 0.45f; leaves = Blocks.CHERRY_LEAVES.defaultBlockState(); }
		else if (biome.is(BiomeTags.IS_TAIGA) || path.contains("grove")) { density = path.contains("old_growth") ? 0.7f : 0.5f; leaves = Blocks.SPRUCE_LEAVES.defaultBlockState(); minH = 6; maxH = path.contains("old_growth") ? 16 : 10; }
		else if (path.contains("birch")) { density = 0.6f; leaves = Blocks.BIRCH_LEAVES.defaultBlockState(); minH = 5; maxH = path.contains("old_growth") ? 12 : 8; }
		else if (path.contains("swamp") || path.contains("mangrove")) { density = 0.4f; leaves = path.contains("mangrove") ? Blocks.MANGROVE_LEAVES.defaultBlockState() : Blocks.OAK_LEAVES.defaultBlockState(); }
		else if (biome.is(BiomeTags.IS_FOREST)) { density = path.contains("flower") ? 0.35f : 0.6f; leaves = Blocks.OAK_LEAVES.defaultBlockState(); }
		else if (biome.is(BiomeTags.IS_SAVANNA)) { density = 0.12f; leaves = Blocks.ACACIA_LEAVES.defaultBlockState(); }
		else if (path.contains("plains") || path.contains("meadow")) { density = 0.04f; leaves = Blocks.OAK_LEAVES.defaultBlockState(); }
		else return 0;

		// Clumpy value noise so canopies form blobs instead of a checkerboard.
		float n = valueNoise(wx / 5.0f, wz / 5.0f);
		// Coarse columns cover several trees: blend towards the average density.
		float cover = s >= 8 ? density : n < density ? 1 : 0;
		if (s >= 8 && hash(wx, wz) % 1000 >= cover * 1000) return 0;
		if (s < 8 && cover == 0) return 0;
		int height = minH + (int) (Math.floorMod(hash(wx * 7, wz * 13), maxH - minH + 1));
		int rgb = color(leaves, table, biome, wx, wz);
		// A canopy slab on top of the tree with open air (the trunk) under it, not a solid wall down to the ground.
		int canopy = Math.max(3, height * 2 / 3);
		return Seg.make(top + height, top + height - canopy + 1, rgb, 15, 0, Seg.MAT_LEAVES, false, table.tex(leaves));
	}

	private void generateColumns(NodeData.Builder b, NodeData existing, int baseX, int baseZ, int s, int k, int g,
								 Compat.BiomeSampler biomes, BlockColors.Table table, int maxSegs) {
		long[][] sample = new long[g * g][];
		for (int j = 0; j < g; j++) {
			for (int i = 0; i < g; i++) {
				int wx = baseX + i * k * s + (s >> 1), wz = baseZ + j * k * s + (s >> 1);
				NoiseColumn column = generator.getBaseColumn(wx, wz, level, random);
				sample[j * g + i] = fromNoiseColumn(column, wx, wz, biomes, table);
			}
		}
		for (int cz = 0; cz < 32; cz++) {
			for (int cx = 0; cx < 32; cx++) {
				int col = NodeData.idx(cx, cz);
				if (existing.known(col)) continue;
				int i = Math.min(g - 1, (cx + k / 2) / k), j = Math.min(g - 1, (cz + k / 2) / k);
				b.set(col, Columns.limit(sample[j * g + i], maxSegs), NodeData.KNOWN);
			}
		}
	}

	private long[] fromNoiseColumn(NoiseColumn column, int wx, int wz, Compat.BiomeSampler biomes, BlockColors.Table table) {
		int maxY = minY + level.getHeight() - 1;
		long[] out = new long[32];
		int n = 0;
		int runTop = Integer.MIN_VALUE, runInfo = 0, runTex = 0;
		for (int y = maxY; y >= minY - 1 && n < out.length; y--) {
			BlockState st = y >= minY ? column.getBlock(y) : null;
			int info = st != null ? table.info(st) : 0;
			boolean solid = BlockColors.renderable(info);
			if (solid && runTop == Integer.MIN_VALUE) {
				runTop = y;
				runInfo = info;
				runTex = table.tex(st);
			} else if ((!solid || BlockColors.material(info) != BlockColors.material(runInfo)) && runTop != Integer.MIN_VALUE) {
				Holder<Biome> biome = biomes.get(wx >> 2, runTop >> 2, wz >> 2);
				int rgb = BiomeTint.color(runInfo, biome, wx, wz);
				int mat = BlockColors.material(runInfo);
				out[n++] = Seg.make(runTop, y + 1, rgb, 0, mat == Seg.MAT_LAVA ? 15 : 0, mat, false, runTex);
				runTop = solid ? y : Integer.MIN_VALUE;
				runInfo = info;
				runTex = st != null ? table.tex(st) : 0;
			}
		}
		return java.util.Arrays.copyOf(out, n);
	}

	private static int color(BlockState state, BlockColors.Table table, Holder<Biome> biome, int wx, int wz) {
		int info = table.info(state);
		if (!BlockColors.renderable(info)) {
			if (state.getFluidState().isEmpty()) return 0x7F7F7F;
			return BiomeTint.tintColor(BlockColors.TINT_WATER, biome, wx, wz);
		}
		return BiomeTint.color(info, biome, wx, wz);
	}

	private int hash(int x, int z) {
		long h = seed ^ (x * 0x9E3779B97F4A7C15L) ^ (z * 0xC2B2AE3D27D4EB4FL);
		h ^= h >>> 31;
		h *= 0xBF58476D1CE4E5B9L;
		h ^= h >>> 29;
		return (int) (h & 0x7FFFFFFF);
	}

	private float valueNoise(float x, float z) {
		int xi = (int) Math.floor(x), zi = (int) Math.floor(z);
		float fx = x - xi, fz = z - zi;
		fx = fx * fx * (3 - 2 * fx);
		fz = fz * fz * (3 - 2 * fz);
		float a = (hash(xi, zi) & 1023) / 1023f, b = (hash(xi + 1, zi) & 1023) / 1023f;
		float c = (hash(xi, zi + 1) & 1023) / 1023f, d = (hash(xi + 1, zi + 1) & 1023) / 1023f;
		return (a * (1 - fx) + b * fx) * (1 - fz) + (c * (1 - fx) + d * fx) * fz;
	}
}
