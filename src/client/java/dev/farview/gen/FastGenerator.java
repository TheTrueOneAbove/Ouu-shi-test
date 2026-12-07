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
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterList;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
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
	private final LevelHeightAccessor level;
	private final ChunkGenerator generator;
	private final RandomState random;
	private final int seaLevel;
	private final int minY;
	private final boolean ceiling;
	private final BlockState defaultBlock;
	private final BlockState defaultFluid;
	private final long seed;
	/** False for the seed generator, whose built-in biomes have no tags bound. */
	private boolean useTags = true;

	private FastGenerator(LevelHeightAccessor level, ChunkGenerator generator, RandomState random, boolean ceiling, long seed) {
		this.level = level;
		this.generator = generator;
		this.random = random;
		this.seaLevel = generator.getSeaLevel();
		this.minY = level.getMinY();
		this.ceiling = ceiling;
		if (generator instanceof NoiseBasedChunkGenerator nb) {
			this.defaultBlock = nb.generatorSettings().value().defaultBlock();
			this.defaultFluid = nb.generatorSettings().value().defaultFluid();
		} else {
			this.defaultBlock = Blocks.STONE.defaultBlockState();
			this.defaultFluid = Blocks.WATER.defaultBlockState();
		}
		this.seed = seed;
	}

	/** @return a generator for the dimension, or null when no integrated server is available (multiplayer). */
	public static FastGenerator create(net.minecraft.server.MinecraftServer server, ResourceKey<Level> dim) {
		if (server == null) return null;
		ServerLevel sl = server.getLevel(dim);
		if (sl == null) return null;
		return new FastGenerator(sl, sl.getChunkSource().getGenerator(), sl.getChunkSource().randomState(),
			sl.dimensionType().hasCeiling(), sl.getSeed());
	}

	/**
	 * A generator that works from the world seed alone, with the built-in vanilla world generation: no server
	 * needed, so it also works on multiplayer servers whose seed you know (/farview seed). Overworld and Nether only,
	 * and only for servers without custom world generation.
	 */
	public static FastGenerator fromSeed(long seed, ResourceKey<Level> dim, int minY, int height) {
		try {
			boolean nether = dim == Level.NETHER;
			if (!nether && dim != Level.OVERWORLD) return null;
			HolderLookup.Provider reg = VanillaRegistries.createWorldLookup();
			Holder<NoiseGeneratorSettings> settings = reg.lookupOrThrow(Registries.NOISE_SETTINGS)
				.getOrThrow(nether ? NoiseGeneratorSettings.NETHER : NoiseGeneratorSettings.OVERWORLD);
			Holder<MultiNoiseBiomeSourceParameterList> preset = reg.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
				.getOrThrow(nether ? MultiNoiseBiomeSourceParameterLists.NETHER : MultiNoiseBiomeSourceParameterLists.OVERWORLD);
			NoiseBasedChunkGenerator gen = new NoiseBasedChunkGenerator(MultiNoiseBiomeSource.createFromPreset(preset), settings);
			RandomState rs = RandomState.create(reg.lookupOrThrow(Registries.NOISE), seed, settings.value());
			FastGenerator fg = new FastGenerator(LevelHeightAccessor.create(minY, height), gen, rs, nether, seed);
			fg.useTags = false;
			return fg;
		} catch (Throwable t) {
			dev.farview.FarView.LOG.warn("Seed generator unavailable", t);
			return null;
		}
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
		int k = ceiling ? Math.max(stepCols, 4) : stepCols;
		int g = 32 / k + 1;
		Compat.BiomeSampler biomes = Compat.biomeSampler(generator, random);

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
				if (hh <= minY) hh = scanHeight(wx, wz);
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

	/** Fallback when the heightmap query finds nothing: read the actual column and take the highest solid block. */
	private int scanHeight(int wx, int wz) {
		NoiseColumn col = generator.getBaseColumn(wx, wz, level, random);
		for (int y = minY + level.getHeight() - 1; y >= minY; y--) {
			BlockState st = col.getBlock(y);
			if (!st.isAir() && st.getFluidState().isEmpty()) return y + 1;
		}
		return minY;
	}

	private long[] column(int top, float slope, Holder<Biome> biome, int wx, int wz, BlockColors.Table table, boolean trees, int s) {
		if (top < minY) return new long[0];
		long[] out = new long[8];
		int n = 0;
		boolean underwater = top < seaLevel - 1 && !defaultFluid.isAir();

		BlockState cap, body;
		if (underwater) {
			cap = biome != null && tagged(biome, BiomeTags.IS_DEEP_OCEAN) ? Blocks.GRAVEL.defaultBlockState() : Blocks.SAND.defaultBlockState();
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
			n = trees(out, n, biome, top, wx, wz, table, s);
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
		if (tagged(biome, BiomeTags.IS_NETHER) || tagged(biome, BiomeTags.IS_END)) {
			return new BlockState[]{stone, stone};
		}
		if (slope > 1.4f) {
			return new BlockState[]{snowy && slope < 2.5f ? Blocks.SNOW_BLOCK.defaultBlockState() : stone, stone};
		}
		String path = biome.unwrapKey().map(k -> k.identifier().getPath()).orElse("");
		if (tagged(biome, BiomeTags.IS_BADLANDS)) {
			return new BlockState[]{slope > 0.6f ? Blocks.TERRACOTTA.defaultBlockState() : Blocks.RED_SAND.defaultBlockState(), Blocks.DYED_TERRACOTTA.orange().defaultBlockState()};
		}
		if (path.contains("desert")) {
			return new BlockState[]{Blocks.SAND.defaultBlockState(), Blocks.SANDSTONE.defaultBlockState()};
		}
		if (tagged(biome, BiomeTags.IS_BEACH) || (top <= seaLevel + 1 && top >= seaLevel - 2 && !path.contains("swamp") && !path.contains("mangrove"))) {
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
		if (path.contains("old_growth") && tagged(biome, BiomeTags.IS_TAIGA)) {
			return new BlockState[]{Blocks.PODZOL.defaultBlockState(), Blocks.DIRT.defaultBlockState()};
		}
		if (path.contains("stony") || path.contains("windswept_gravelly")) {
			return new BlockState[]{stone, stone};
		}
		return new BlockState[]{Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState()};
	}

	/**
	 * Biome tag test that also works for the seed-only generator, whose built-in biomes have no tags bound: falls
	 * back to the biome's name.
	 */
	private boolean tagged(Holder<Biome> biome, net.minecraft.tags.TagKey<Biome> tag) {
		if (useTags && biome.is(tag)) return true;
		String p = biome.unwrapKey().map(k -> k.identifier().getPath()).orElse("");
		if (tag == BiomeTags.IS_JUNGLE) return p.contains("jungle") || p.contains("bamboo");
		if (tag == BiomeTags.IS_TAIGA) return p.contains("taiga");
		if (tag == BiomeTags.IS_FOREST) return p.contains("forest") && !p.contains("crimson") && !p.contains("warped");
		if (tag == BiomeTags.IS_SAVANNA) return p.contains("savanna");
		if (tag == BiomeTags.IS_BADLANDS) return p.contains("badlands");
		if (tag == BiomeTags.IS_BEACH) return p.contains("beach");
		if (tag == BiomeTags.IS_DEEP_OCEAN) return p.startsWith("deep_");
		if (tag == BiomeTags.IS_NETHER) return p.contains("nether") || p.contains("crimson") || p.contains("warped") || p.contains("soul_sand") || p.contains("basalt");
		if (tag == BiomeTags.IS_END) return p.startsWith("end_") || p.contains("the_end") || p.contains("small_end");
		return false;
	}

	private enum Shape { BLOB, CONE, FLAT }

	private record Species(float density, BlockState leaves, BlockState log, Shape shape, int minH, int maxH) {}

	private Species species(Holder<Biome> biome, String path) {
		if (tagged(biome, BiomeTags.IS_JUNGLE)) return new Species(path.contains("sparse") ? 0.35f : 0.8f, Blocks.JUNGLE_LEAVES.defaultBlockState(), Blocks.JUNGLE_LOG.defaultBlockState(), Shape.BLOB, 7, 14);
		if (path.contains("pale_garden")) return new Species(0.7f, Blocks.PALE_OAK_LEAVES.defaultBlockState(), Blocks.PALE_OAK_LOG.defaultBlockState(), Shape.FLAT, 5, 8);
		if (path.contains("dark_forest")) return new Species(0.9f, Blocks.DARK_OAK_LEAVES.defaultBlockState(), Blocks.DARK_OAK_LOG.defaultBlockState(), Shape.FLAT, 5, 8);
		if (path.contains("cherry")) return new Species(0.45f, Blocks.CHERRY_LEAVES.defaultBlockState(), Blocks.CHERRY_LOG.defaultBlockState(), Shape.FLAT, 4, 7);
		if (tagged(biome, BiomeTags.IS_TAIGA) || path.contains("grove")) {
			boolean old = path.contains("old_growth");
			return new Species(old ? 0.7f : 0.5f, Blocks.SPRUCE_LEAVES.defaultBlockState(), Blocks.SPRUCE_LOG.defaultBlockState(), Shape.CONE, 6, old ? 16 : 10);
		}
		if (path.contains("birch")) return new Species(0.6f, Blocks.BIRCH_LEAVES.defaultBlockState(), Blocks.BIRCH_LOG.defaultBlockState(), Shape.BLOB, 5, path.contains("old_growth") ? 12 : 8);
		if (path.contains("mangrove")) return new Species(0.4f, Blocks.MANGROVE_LEAVES.defaultBlockState(), Blocks.MANGROVE_LOG.defaultBlockState(), Shape.FLAT, 4, 8);
		if (path.contains("swamp")) return new Species(0.4f, Blocks.OAK_LEAVES.defaultBlockState(), Blocks.OAK_LOG.defaultBlockState(), Shape.FLAT, 4, 6);
		if (tagged(biome, BiomeTags.IS_FOREST)) return new Species(path.contains("flower") ? 0.35f : 0.6f, Blocks.OAK_LEAVES.defaultBlockState(), Blocks.OAK_LOG.defaultBlockState(), Shape.BLOB, 4, 7);
		if (tagged(biome, BiomeTags.IS_SAVANNA)) return new Species(0.12f, Blocks.ACACIA_LEAVES.defaultBlockState(), Blocks.ACACIA_LOG.defaultBlockState(), Shape.FLAT, 5, 8);
		if (path.contains("plains") || path.contains("meadow")) return new Species(0.04f, Blocks.OAK_LEAVES.defaultBlockState(), Blocks.OAK_LOG.defaultBlockState(), Shape.BLOB, 4, 6);
		return null;
	}

	private static final float[] BLOB_R = {2.3f, 2.3f, 2.2f, 1.6f, 1.1f};
	private static final int CELL = 6;

	/**
	 * Fake trees, placed from the world seed: one candidate tree per 6x6 cell (jittered), each with a trunk and a
	 * species-shaped canopy (round oak/birch/jungle, spruce cone, flat acacia/dark oak), so forests look like forests
	 * instead of random blobs. Coarse columns (8+ blocks) just get an average canopy slab.
	 * @return the new segment count
	 */
	private int trees(long[] out, int n, Holder<Biome> biome, int top, int wx, int wz, BlockColors.Table table, int s) {
		if (biome == null || top < seaLevel) return n;
		String path = biome.unwrapKey().map(k -> k.identifier().getPath()).orElse("");
		Species sp = species(biome, path);
		if (sp == null) return n;
		int rgb = color(sp.leaves, table, biome, wx, wz);
		int leafTex = table.tex(sp.leaves);
		if (s >= 8) {
			if (hash(wx, wz) % 1000 >= sp.density * 1000) return n;
			int height = sp.minH + Math.floorMod(hash(wx * 7, wz * 13), sp.maxH - sp.minH + 1);
			int canopy = Math.max(3, height * 2 / 3);
			out[n++] = Seg.make(top + height, top + height - canopy + 1, rgb, 15, 0, Seg.MAT_LEAVES, false, leafTex);
			return n;
		}
		// Clumpy density so forests have clearings and thick stands.
		float clump = 0.45f + 1.1f * valueNoise(wx / 28.0f, wz / 28.0f);
		float p = Math.min(1f, sp.density * 1.4f * clump);
		int cx = Math.floorDiv(wx, CELL), cz = Math.floorDiv(wz, CELL);
		int bestHi = Integer.MIN_VALUE, bestLo = 0, trunkTop = 0;
		boolean onTrunk = false;
		double slack = (s - 1) / 2.0;
		for (int j = -1; j <= 1; j++) {
			for (int i = -1; i <= 1; i++) {
				int ix = cx + i, iz = cz + j;
				int h = hash(ix * 31 + 7, iz * 17 + 3);
				if ((h & 1023) / 1024f >= p) continue;
				int tx = ix * CELL + 1 + ((h >> 10) & 3), tz = iz * CELL + 1 + ((h >> 12) & 3);
				int height = sp.minH + ((h >> 14) & 0xFFFF) % (sp.maxH - sp.minH + 1);
				double d = Math.max(0, Math.hypot(wx - tx, wz - tz) - slack);
				int lo, hi;
				switch (sp.shape) {
					case CONE -> {
						double r = 2.6;
						if (d > r) continue;
						lo = 3;
						hi = (int) Math.floor(height + 1 - d * (height - 2) / r);
						if (hi < lo) continue;
					}
					case FLAT -> {
						if (d > 3.2) continue;
						lo = height - 1;
						hi = d <= 2.1 ? height + 1 : height;
					}
					default -> {
						lo = Integer.MAX_VALUE;
						hi = Integer.MIN_VALUE;
						for (int k = 0; k < BLOB_R.length; k++) {
							if (BLOB_R[k] >= d) {
								lo = Math.min(lo, height - 3 + k);
								hi = Math.max(hi, height - 3 + k);
							}
						}
						if (hi == Integer.MIN_VALUE) continue;
					}
				}
				if (d <= 0.5) onTrunk = true;
				if (hi > bestHi) {
					bestHi = hi;
					bestLo = lo;
					trunkTop = height;
				}
			}
		}
		if (bestHi == Integer.MIN_VALUE) return n;
		out[n++] = Seg.make(top + bestHi, top + Math.max(1, bestLo), rgb, 15, 0, Seg.MAT_LEAVES, false, leafTex);
		if (onTrunk && bestLo - 1 >= 1) {
			BlockState log = sp.log;
			out[n++] = Seg.make(top + bestLo - 1, top + 1, color(log, table, biome, wx, wz), 13, 0, Seg.MAT_SOLID, false, table.tex(log));
		}
		return n;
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
