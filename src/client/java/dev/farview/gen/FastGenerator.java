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
		int g = 32 / k + 1;
		Compat.BiomeSampler biomes = Compat.biomeSampler(generator, random);

		NodeData.Builder b = existing.edit();
		if (ceiling) {
			generateColumns(b, existing, baseX, baseZ, s, k, g, biomes, table, maxSegs);
			return b;
		}

		TreeField tf = trees && s < 8 ? buildTrees(baseX, baseZ, span, biomes) : null;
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
				long[] segs = column(top, slope, biome, wx, wz, table, trees, s, tf);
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

	private long[] column(int top, float slope, Holder<Biome> biome, int wx, int wz, BlockColors.Table table, boolean trees, int s, TreeField tf) {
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
		} else if (trees && slope <= 1.5f) {
			n = trees(out, n, biome, top, wx, wz, table, s, tf);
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

	private record Tree(int x, int z, int height, float tint, TreeData.Spec spec) {}

	/** Trees of the chunks around one node, bucketed by chunk for quick lookup. */
	private static final class TreeField {
		final java.util.HashMap<Long, java.util.ArrayList<Tree>> buckets = new java.util.HashMap<>();
	}

	private static long bucket(int cx, int cz) { return ((long) cx << 32) ^ (cz & 0xFFFFFFFFL); }

	private static long mix(long seed, int cx, int cz) {
		long h = seed ^ (cx * 0x9E3779B97F4A7C15L) ^ (cz * 0xC2B2AE3D27D4EB4FL);
		h ^= h >>> 32;
		h *= 0xBF58476D1CE4E5B9L;
		h ^= h >>> 29;
		return h;
	}

	/**
	 * Seed-driven tree layout for the chunks around a node: for each chunk, the biome's real tree features (from the
	 * game's world generation data) say how many trees of which species to grow; their positions and heights come from a
	 * random generator seeded with the world seed and the chunk, so the layout is the same every time and every
	 * player gets the same forest. Positions are uniform random per chunk, like vanilla's placement.
	 */
	private TreeField buildTrees(int baseX, int baseZ, int span, Compat.BiomeSampler biomes) {
		TreeField tf = new TreeField();
		int cx0 = Math.floorDiv(baseX - 24, 16), cx1 = Math.floorDiv(baseX + span + 24, 16);
		int cz0 = Math.floorDiv(baseZ - 24, 16), cz1 = Math.floorDiv(baseZ + span + 24, 16);
		for (int cz = cz0; cz <= cz1; cz++) {
			for (int cx = cx0; cx <= cx1; cx++) {
				Holder<Biome> biome = biomes.get((cx * 16 + 8) >> 2, (seaLevel + 8) >> 2, (cz * 16 + 8) >> 2);
				if (biome == null) continue;
				java.util.List<TreeData.Spec> specs = TreeData.forBiome(biome.value());
				if (specs.isEmpty()) continue;
				net.minecraft.util.RandomSource r = net.minecraft.util.RandomSource.create(mix(seed, cx, cz));
				// How many trees of which species this chunk gets.
				java.util.ArrayList<TreeData.Spec> picks = new java.util.ArrayList<>();
				for (TreeData.Spec sp : specs) {
					int cnt = (int) sp.perChunk();
					if (r.nextDouble() < sp.perChunk() - cnt) cnt++;
					for (int i = 0; i < cnt; i++) picks.add(sp);
				}
				int total = Math.min(picks.size(), 96);
				if (total == 0) continue;
				// Spread them over the chunk on a jittered grid instead of dropping them at random: real forests have trees
				// with some room between them, while random placement piles them into clumps and leaves bald patches.
				int g = (int) Math.ceil(Math.sqrt(total));
				int[] cells = new int[g * g];
				for (int i = 0; i < cells.length; i++) cells[i] = i;
				for (int i = cells.length - 1; i > 0; i--) {
					int j = r.nextInt(i + 1), t = cells[i];
					cells[i] = cells[j];
					cells[j] = t;
				}
				float cs = 16.0f / g;
				java.util.ArrayList<Tree> list = new java.util.ArrayList<>(total);
				for (int i = 0; i < total; i++) {
					TreeData.Spec sp = picks.get(r.nextInt(picks.size()));
					int cell = cells[i];
					int x = cx * 16 + Math.min(15, (int) ((cell % g + 0.15f + 0.7f * r.nextFloat()) * cs));
					int z = cz * 16 + Math.min(15, (int) ((cell / g + 0.15f + 0.7f * r.nextFloat()) * cs));
					int h = Math.max(3, sp.height().applyAsInt(r));
					// Every tree gets its own slightly different green, so a forest reads as individual trees.
					float tint = 0.86f + 0.24f * r.nextFloat();
					list.add(new Tree(x, z, h, tint, sp));
				}
				tf.buckets.put(bucket(cx, cz), list);
			}
		}
		return tf;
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

	private static int shade(int rgb, float f) {
		int r = Math.min(255, Math.round(((rgb >> 16) & 0xFF) * f));
		int g = Math.min(255, Math.round(((rgb >> 8) & 0xFF) * f));
		int b = Math.min(255, Math.round((rgb & 0xFF) * f));
		return r << 16 | g << 8 | b;
	}

	/** Round canopies: four layers (two wide, a narrower one, a small cap), as vanilla oak and birch grow them. */
	private static final float[] BLOB_R = {-0.1f, -0.1f, -0.9f, -1.5f};

	/**
	 * Fake trees: a trunk and a species-shaped canopy for each tree in {@link #buildTrees}, so forests have the real
	 * density and species mix of the biome. Coarse columns (8+ blocks) just get an average canopy slab.
	 * @return the new segment count
	 */
	private int trees(long[] out, int n, Holder<Biome> biome, int top, int wx, int wz, BlockColors.Table table, int s, TreeField tf) {
		if (biome == null || top < seaLevel) return n;
		if (tf == null) {
			// Coarse column: average canopy over the biome's main species.
			java.util.List<TreeData.Spec> specs = TreeData.forBiome(biome.value());
			if (specs.isEmpty() || hash(wx, wz) % 1000 >= coverage(biome) * 1000) return n;
			TreeData.Spec best = specs.get(0);
			for (TreeData.Spec sp : specs) if (sp.perChunk() > best.perChunk()) best = sp;
			int height = Math.max(4, best.height().applyAsInt(net.minecraft.util.RandomSource.create(hash(wx * 7, wz * 13))));
			int canopy = Math.max(3, height * 2 / 3);
			int rgb = shade(color(best.leaves(), table, biome, wx, wz), 0.86f + 0.24f * ((hash(wx * 3, wz * 5) & 0xFF) / 255f));
			out[n++] = Seg.make(top + height, top + height - canopy + 1, rgb, 15, 0, Seg.MAT_LEAVES, false, table.tex(best.leaves()));
			return n;
		}
		double slack = (s - 1) / 2.0;
		int bestHi = Integer.MIN_VALUE, bestLo = 0;
		Tree bestTree = null, trunkTree = null;
		int trunkLo = 1;
		int cx = Math.floorDiv(wx, 16), cz = Math.floorDiv(wz, 16);
		for (int j = -1; j <= 1; j++) {
			for (int i = -1; i <= 1; i++) {
				java.util.ArrayList<Tree> list = tf.buckets.get(bucket(cx + i, cz + j));
				if (list == null) continue;
				for (int q = 0, m = list.size(); q < m; q++) {
					Tree t = list.get(q);
					TreeData.Spec sp = t.spec;
					double R = sp.radius() + 0.4;
					double dx = wx - t.x, dz = wz - t.z, reach = R + 0.8 + slack;
					double d2 = dx * dx + dz * dz;
					if (d2 > reach * reach) continue;
					double d = Math.max(0, Math.sqrt(d2) - slack);
					int height = t.height, lo, hi;
					switch (sp.shape()) {
						case TreeData.CONE -> {
							double r = R + 0.6;
							if (d > r) continue;
							lo = 3;
							hi = (int) Math.floor(height + 1 - d * (height - 2) / r);
							// Spruce-like steps: every other layer pulls in at the edge.
							if (s <= 1 && r - d < 1.2 && ((hi + (hash(wx, wz) & 1)) & 1) == 0) hi--;
							if (hi < lo) continue;
						}
						case TreeData.FLAT -> {
							double r = R + 0.8;
							if (d > r) continue;
							lo = height - 1;
							hi = d <= R - 0.6 ? height + 1 : height;
						}
						default -> {
							lo = Integer.MAX_VALUE;
							hi = Integer.MIN_VALUE;
							for (int k = 0; k < BLOB_R.length; k++) {
								// Ragged edges like vanilla (it drops random corner leaves): a quarter of the outermost ring
								// of each layer is left out, so canopies read as leaves, not as smooth domes.
								boolean edge = s <= 1 && R + BLOB_R[k] - d < 0.9 && (hash(wx * 31 + k, wz * 17 + t.x) & 3) == 0;
								if (R + BLOB_R[k] >= d && !edge) {
									lo = Math.min(lo, height - 2 + k);
									hi = Math.max(hi, height - 2 + k);
								}
							}
							if (hi == Integer.MIN_VALUE) continue;
						}
					}
					// Giant species (dark oak, jungle giants) stand on 2x2 trunks.
					if (d <= (sp.radius() >= 4 ? 1.0 : 0.5)) {
						trunkTree = t;
						trunkLo = lo;
					}
					if (hi > bestHi) {
						bestHi = hi;
						bestLo = lo;
						bestTree = t;
					}
				}
			}
		}
		if (bestTree == null) return n;
		TreeData.Spec sp = bestTree.spec;
		int leaf = shade(color(sp.leaves(), table, biome, wx, wz), bestTree.tint);
		int lt = table.tex(sp.leaves());
		int lo = top + Math.max(1, bestLo), hi = top + bestHi;
		if (s <= 2 && hi - lo >= 2) {
			// Darker underside: the lower half of the canopy gets less sky light, like real leaf shade.
			int mid = (lo + hi) >> 1;
			out[n++] = Seg.make(hi, mid + 1, leaf, 15, 0, Seg.MAT_LEAVES, false, lt);
			out[n++] = Seg.make(mid, lo, shade(leaf, 0.86f), 11, 0, Seg.MAT_LEAVES, false, lt);
		} else {
			out[n++] = Seg.make(hi, lo, leaf, 15, 0, Seg.MAT_LEAVES, false, lt);
		}
		if (trunkTree != null) {
			// The trunk runs from the ground up to the bottom of its own canopy, but never into the leaves drawn above it
			// (overlapping segments are invalid).
			int trunkTop = Math.min(trunkLo, Math.max(1, bestLo)) - 1;
			if (trunkTop >= 1) {
				BlockState log = trunkTree.spec.log();
				out[n++] = Seg.make(top + trunkTop, top + 1, shade(color(log, table, biome, wx, wz), 0.92f + 0.16f * (trunkTree.tint - 0.86f) / 0.24f), 13, 0,
					Seg.MAT_SOLID, false, table.tex(log));
			}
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
