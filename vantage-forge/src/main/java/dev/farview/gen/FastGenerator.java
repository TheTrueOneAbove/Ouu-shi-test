package dev.farview.gen;

import dev.farview.color.BiomeTint;
import dev.farview.color.BlockColors;
import dev.farview.core.Columns;
import dev.farview.core.NodeData;
import dev.farview.core.NodeKey;
import dev.farview.core.Seg;
import dev.farview.v.Compat;
import dev.farview.v.TreeData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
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
	/** Decorated chunks for {@link TreeData#place}, most recently used kept (a few KB each). */
	private final java.util.Map<Long, TreeData.ChunkTrees> treeCache = java.util.Collections.synchronizedMap(
		new java.util.LinkedHashMap<>(256, 0.75f, true) {
			@Override protected boolean removeEldestEntry(java.util.Map.Entry<Long, TreeData.ChunkTrees> e) { return size() > 1024; }
		});
	/** False for the seed generator, whose built-in biomes have no tags bound. */
	private boolean useTags = true;

	private FastGenerator(LevelHeightAccessor level, ChunkGenerator generator, RandomState random, boolean ceiling, long seed) {
		this.level = level;
		this.generator = generator;
		this.random = random;
		this.seaLevel = generator.getSeaLevel();
		this.minY = level.getMinBuildHeight();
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
	 * needed, so it also works on multiplayer servers whose seed you know (/vantage seed). Overworld and Nether only,
	 * and only for servers without custom world generation.
	 */
	public static FastGenerator fromSeed(long seed, ResourceKey<Level> dim, int minY, int height) {
		try {
			boolean nether = dim == Level.NETHER;
			if (!nether && dim != Level.OVERWORLD) return null;
			HolderLookup.Provider reg = Compat.builtinRegistries();
			Holder<NoiseGeneratorSettings> settings = reg.lookupOrThrow(Registries.NOISE_SETTINGS)
				.getOrThrow(nether ? NoiseGeneratorSettings.NETHER : NoiseGeneratorSettings.OVERWORLD);
			Holder<MultiNoiseBiomeSourceParameterList> preset = reg.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
				.getOrThrow(nether ? MultiNoiseBiomeSourceParameterLists.NETHER : MultiNoiseBiomeSourceParameterLists.OVERWORLD);
			NoiseBasedChunkGenerator gen = new NoiseBasedChunkGenerator(MultiNoiseBiomeSource.createFromPreset(preset), settings);
			RandomState rs = Compat.randomState(settings.value(), reg.lookupOrThrow(Registries.NOISE), seed);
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
		// Far samples are cheap one by one: sample twice as densely there (interpolating across 4 columns of a far
		// node smeared single hills over ~128 blocks, e.g. into the sea).
		if (!ceiling && Compat.CHEAP_POINTS && k * s > 4 && k > 1) k >>= 1;
		int g = 32 / k + 1;
		Compat.BiomeSampler biomes = Compat.biomeSampler(generator, random);

		NodeData.Builder b = existing.edit();
		if (ceiling) {
			generateColumns(b, existing, baseX, baseZ, s, k, g, biomes, table, maxSegs);
			return b;
		}

		// One batched noise evaluation for the whole grid; per-column vanilla queries are the fallback.
		int[] fast = Compat.heights(generator, random, level, baseX + (s >> 1), baseZ + (s >> 1), g, k * s);
		int[] h = new int[g * g];
		@SuppressWarnings("unchecked")
		Holder<Biome>[] bio = new Holder[g * g];
		for (int j = 0; j < g; j++) {
			for (int i = 0; i < g; i++) {
				int wx = baseX + i * k * s + (s >> 1);
				int wz = baseZ + j * k * s + (s >> 1);
				int hh = fast != null ? fast[j * g + i] : generator.getBaseHeight(wx, wz, Heightmap.Types.OCEAN_FLOOR_WG, level, random);
				if (hh <= minY) hh = scanHeight(wx, wz);
				h[j * g + i] = hh;
				bio[j * g + i] = biomes.get(wx >> 2, Math.max(hh, seaLevel) >> 2, wz >> 2);
			}
		}

		// Tints are averaged over neighbouring grid points so biome borders fade; past the node edge ask the source,
		// which gives the neighbour node the same value there (no seam).
		final int step = k * s, gg = g;
		BiomeTint.Sampler tint = (x, z) -> {
			int i = Math.round((x - baseX - (s >> 1)) / (float) step), j = Math.round((z - baseZ - (s >> 1)) / (float) step);
			return i >= 0 && i < gg && j >= 0 && j < gg ? bio[j * gg + i] : biomes.get(x >> 2, seaLevel >> 2, z >> 2);
		};
		java.util.TreeMap<Integer, Vox>[] vox = trees && s < 8 ? placeTrees(baseX, baseZ, span, s, k, g, h, biomes) : null;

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
				long[] segs = column(top, slope, biome, tint, Math.max(4, step), wx, wz, table, trees, s, vox == null ? null : vox[(cz << 5) | cx]);
				b.set(col, Columns.limit(segs, maxSegs), (byte) (NodeData.KNOWN | NodeData.GEN));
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

	private long[] column(int top, float slope, Holder<Biome> biome, BiomeTint.Sampler tint, int tr, int wx, int wz, BlockColors.Table table, boolean trees, int s,
						  java.util.TreeMap<Integer, Vox> vox) {
		if (top < minY) return new long[0];
		long[] out = new long[8 + (vox == null ? 0 : vox.size())];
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

		int capRgb = color(cap, table, tint, tr, wx, wz);
		int bodyRgb = color(body, table, tint, tr, wx, wz);

		if (underwater) {
			int water = color(defaultFluid, table, tint, tr, wx, wz);
			out[n++] = Seg.make(seaLevel - 1, top + 1, water, 15, fluidLight(), matOf(defaultFluid, table), false, fluidTex(table));
		} else if (vox != null) {
			n = trees(out, n, biome, top, wx, wz, table, vox, s);
		} else if (trees && s >= 8 && slope <= 1.5f && biome != null && top >= seaLevel) {
			// Far columns cover many trees, each under a pixel: tint the ground by the biome's canopy instead of
			// drawing guessed tree geometry (no phantom forests, no extra quads).
			java.util.List<TreeData.Spec> specs = TreeData.forBiome(biome.value());
			if (!specs.isEmpty()) {
				TreeData.Spec best = specs.get(0);
				for (TreeData.Spec sp : specs) if (sp.perChunk() > best.perChunk()) best = sp;
				capRgb = blend(capRgb, color(best.leaves(), table, tint, tr, wx, wz), coverage(biome));
			}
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
		boolean snowy = biome.value().coldEnoughToSnow(new BlockPos(wx, top + 1, wz));
		if (tagged(biome, BiomeTags.IS_NETHER) || tagged(biome, BiomeTags.IS_END)) {
			return new BlockState[]{stone, stone};
		}
		if (slope > 1.4f) {
			return new BlockState[]{snowy && slope < 2.5f ? Blocks.SNOW_BLOCK.defaultBlockState() : stone, stone};
		}
		String path = biome.unwrapKey().map(k -> k.location().getPath()).orElse("");
		if (tagged(biome, BiomeTags.IS_BADLANDS)) {
			return new BlockState[]{slope > 0.6f ? Blocks.TERRACOTTA.defaultBlockState() : Blocks.RED_SAND.defaultBlockState(), Blocks.ORANGE_TERRACOTTA.defaultBlockState()};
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
		String p = biome.unwrapKey().map(k -> k.location().getPath()).orElse("");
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

	/** The tree blocks at one height of a node column: how many cells of the column's area are logs and leaves. */
	static final class Vox {
		BlockState logState, leafState;
		int logs, leaves;
		float tint;
	}

	/** Expected canopy coverage (0..1) of a biome, for coarse columns that cover many trees. */
	private float coverage(Holder<Biome> biome) {
		double cov = 0;
		for (TreeData.Spec sp : TreeData.forBiome(biome.value())) {
			double r = sp.radius() + 0.6;
			cov += sp.perChunk() * Math.PI * r * r / 256.0;
		}
		return (float) Math.min(0.92, cov);
	}

	private static int blend(int a, int b, float t) {
		int r = Math.round(((a >> 16) & 0xFF) * (1 - t) + ((b >> 16) & 0xFF) * t);
		int g = Math.round(((a >> 8) & 0xFF) * (1 - t) + ((b >> 8) & 0xFF) * t);
		int bl = Math.round((a & 0xFF) * (1 - t) + (b & 0xFF) * t);
		return r << 16 | g << 8 | bl;
	}

	private static int shade(int rgb, float f) {
		int r = Math.min(255, Math.round(((rgb >> 16) & 0xFF) * f));
		int g = Math.min(255, Math.round(((rgb >> 8) & 0xFF) * f));
		int b = Math.min(255, Math.round((rgb & 0xFF) * f));
		return r << 16 | g << 8 | b;
	}

	/** The node's trees, placed by the game's own decoration step on our generated ground, filed by node column. */
	@SuppressWarnings("unchecked")
	private java.util.TreeMap<Integer, Vox>[] placeTrees(int baseX, int baseZ, int span, int s, int k, int g, int[] h, Compat.BiomeSampler biomes) {
		java.util.TreeMap<Integer, Vox>[] cols = new java.util.TreeMap[NodeData.COLUMNS];
		int step = k * s, off = s >> 1;
		java.util.function.IntBinaryOperator ground = (x, z) -> {
			float fi = net.minecraft.util.Mth.clamp((x - baseX - off) / (float) step, 0f, g - 1f), fj = net.minecraft.util.Mth.clamp((z - baseZ - off) / (float) step, 0f, g - 1f);
			int i0 = (int) fi, j0 = (int) fj, i1 = Math.min(i0 + 1, g - 1), j1 = Math.min(j0 + 1, g - 1);
			float fx = fi - i0, fz = fj - j0;
			float hf = (h[j0 * g + i0] * (1 - fx) + h[j0 * g + i1] * fx) * (1 - fz) + (h[j1 * g + i0] * (1 - fx) + h[j1 * g + i1] * fx) * fz;
			return Math.round(hf);
		};
		TreeData.place(generator, seed, biomes, baseX, baseZ, baseX + span, baseZ + span, ground, seaLevel, minY, level.getHeight(), step, treeCache,
			// Each ~3-block cell gets its own shade, so a forest reads as individual trees.
			(p, st, log) -> putVox(cols, baseX, baseZ, s, p, st, log, 0.86f + 0.24f * ((hash(Math.floorDiv(p.getX(), 3), Math.floorDiv(p.getZ(), 3)) & 0xFF) / 255f)));
		return cols;
	}

	private static void putVox(java.util.TreeMap<Integer, Vox>[] cols, int baseX, int baseZ, int s, BlockPos p, BlockState st, boolean log, float tint) {
		int cx = Math.floorDiv(p.getX() - baseX, s), cz = Math.floorDiv(p.getZ() - baseZ, s);
		if (cx < 0 || cx > 31 || cz < 0 || cz > 31) return;
		int c = (cz << 5) | cx;
		if (cols[c] == null) cols[c] = new java.util.TreeMap<>();
		Vox v = cols[c].computeIfAbsent(p.getY(), y -> new Vox());
		if (log) { if (v.logs++ == 0) { v.logState = st; v.tint = tint; } }
		else if (v.leaves++ == 0) { v.leafState = st; if (v.logs == 0) v.tint = tint; }
	}

	/**
	 * What a column shows at one height. Full-detail columns show every block; a wider column only shows a block that
	 * fills enough of its area, so a 1-block trunk or a spruce tip does not become a 2 or 4 block wide pillar.
	 * Logs win over leaves, as the trunk is placed through foliage in vanilla.
	 * @return whether it is a log, leaves, or nothing (null)
	 */
	static Boolean pick(Vox v, int s) {
		int area = s * s;
		int logMin = s <= 2 ? 1 : area / 4, leafMin = s == 1 ? 1 : Math.max(2, area / 8);
		if (v.logs >= logMin) return Boolean.TRUE;
		if (v.leafState != null && v.leaves + v.logs >= leafMin) return Boolean.FALSE;
		return null;
	}

	/**
	 * A column's tree blocks as segments, top down: every run of the same block becomes one segment and gaps stay
	 * open, so canopies, branches and trunks keep the exact shape vanilla gives them.
	 * @return the new segment count
	 */
	private int trees(long[] out, int n, Holder<Biome> biome, int top, int wx, int wz, BlockColors.Table table,
		java.util.TreeMap<Integer, Vox> vox, int s) {
		int hi = Integer.MIN_VALUE, lo = 0;
		BlockState run = null;
		boolean runLog = false;
		float tint = 1;
		boolean first = true;
		for (var e : vox.descendingMap().entrySet()) {
			int y = e.getKey();
			if (y <= top) break; // never inside the terrain
			Vox v = e.getValue();
			Boolean log = pick(v, s);
			if (log == null) continue;
			BlockState st = log ? v.logState : v.leafState;
			if (run != null && y == lo - 1 && st == run) {
				lo = y;
				continue;
			}
			if (run != null) {
				n = treeSeg(out, n, run, runLog, tint, hi, lo, first, biome, wx, wz, table);
				first = false;
			}
			run = st;
			runLog = log;
			tint = v.tint;
			hi = lo = y;
		}
		if (run != null) n = treeSeg(out, n, run, runLog, tint, hi, lo, first, biome, wx, wz, table);
		return n;
	}

	private int treeSeg(long[] out, int n, BlockState state, boolean log, float tint, int hi, int lo, boolean first,
						Holder<Biome> biome, int wx, int wz, BlockColors.Table table) {
		// Every tree gets its own slightly different shade, so a forest reads as individual trees; leaves under other
		// leaves get less sky light, like real canopy shade.
		int rgb = shade(color(state, table, biome, wx, wz), log ? 0.92f + 0.16f * (tint - 0.86f) / 0.24f : tint);
		int sky = first ? 15 : 14; // outer tree faces see the sky; 11-13 made LOD trees swamp-dark
		out[n++] = Seg.make(hi, lo, rgb, sky, 0, log ? Seg.MAT_SOLID : Seg.MAT_LEAVES, false, table.tex(state));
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
				b.set(col, Columns.limit(sample[j * g + i], maxSegs), (byte) (NodeData.KNOWN | NodeData.GEN));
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

	private static int color(BlockState state, BlockColors.Table table, BiomeTint.Sampler tint, int r, int wx, int wz) {
		int info = table.info(state);
		if (!BlockColors.renderable(info)) {
			if (state.getFluidState().isEmpty()) return 0x7F7F7F;
			return BiomeTint.blendTint(BlockColors.TINT_WATER, tint, wx, wz, r);
		}
		return BiomeTint.color(info, tint, wx, wz, r);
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
}
