package dev.farview.v;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.ToIntFunction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.placement.CountPlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.placement.RarityFilter;

/**
 * Reads how a biome grows trees from the game's own world generation data (how many per chunk, which species, trunk
 * heights, canopy shapes), so fake LOD forests follow the real ones, including modded biomes and trees.
 */
public final class TreeData {
	private TreeData() {}


	/** One kind of tree in a biome. {@code perChunk} is the expected number of attempts per 16x16 chunk. */
	public record Spec(double perChunk, BlockState leaves, BlockState log, int radius, ToIntFunction<RandomSource> height, Object tree) {}

	private static final java.util.Map<Biome, List<Spec>> CACHE = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
	private static final int VEGETAL_DECORATION = 9;

	public static List<Spec> forBiome(Biome biome) {
		return CACHE.computeIfAbsent(biome, b -> {
			List<Spec> out = new ArrayList<>();
			try {
				List<HolderSet<PlacedFeature>> steps = b.getGenerationSettings().features();
				if (steps.size() > VEGETAL_DECORATION) {
					for (Holder<PlacedFeature> pf : steps.get(VEGETAL_DECORATION)) placed(pf.value(), 1.0, out, 0);
				}
			} catch (Throwable t) {
				dev.farview.FarView.LOG.warn("Could not read tree data for a biome", t);
			}
			return List.copyOf(out);
		});
	}

	/** Expected attempts per chunk multiplier from the placement modifiers (count, rarity). */
	static double multiplier(List<PlacementModifier> mods) {
		double m = 1;
		for (PlacementModifier p : mods) {
			if (p instanceof CountPlacement c) {
				// Mean of the count provider (it may be a weighted mix such as "10, plus 1 with 10% chance").
				RandomSource r = RandomSource.create(11L);
				double sum = 0;
				try {
					java.lang.reflect.Method cm = net.minecraft.world.level.levelgen.placement.CountPlacement.class
						.getDeclaredMethod("count", RandomSource.class, BlockPos.class);
					cm.setAccessible(true);
					for (int i = 0; i < 256; i++) sum += (Integer) cm.invoke(c, r, BlockPos.ZERO);
				} catch (Throwable ex) {
					sum = 256;
				}
				m *= sum / 256.0;
			}
			else if (p instanceof RarityFilter rf) {
				try {
					java.lang.reflect.Field f = RarityFilter.class.getDeclaredField("chance");
					f.setAccessible(true);
					m /= Math.max(1, f.getInt(rf));
				} catch (Throwable ignored) {
					// keep the multiplier as is
				}
			}
		}
		return m;
	}

	static BlockState state(java.util.function.Supplier<BlockState> s, BlockState fallback) {
		try {
			BlockState st = s.get();
			return st == null ? fallback : st;
		} catch (Throwable t) {
			return fallback;
		}
	}

	static final RandomSource RND = RandomSource.create(7L);
	static final BlockPos ORIGIN = BlockPos.ZERO;

	private static void placed(PlacedFeature pf, double w, List<Spec> out, int depth) {
		if (depth > 5 || w <= 0) return;
		configured(pf.feature().value(), w * multiplier(pf.placement()), out, depth);
	}

	private static void configured(net.minecraft.world.level.levelgen.feature.ConfiguredFeature<?, ?> cf, double w, List<Spec> out, int depth) {
		if (depth > 5 || w <= 0) return;
		Object cfg = cf.config();
		if (cfg instanceof net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration t) {
			BlockState leaves = state(() -> t.foliageProvider.getState(RND, ORIGIN), net.minecraft.world.level.block.Blocks.OAK_LEAVES.defaultBlockState());
			BlockState log = state(() -> t.trunkProvider.getState(RND, ORIGIN), net.minecraft.world.level.block.Blocks.OAK_LOG.defaultBlockState());
			int r = Math.max(1, t.foliagePlacer.foliageRadius(RND, 5));
			out.add(new Spec(w, leaves, log, r, t.trunkPlacer::getTreeHeight, t));
		} else if (cfg instanceof net.minecraft.world.level.levelgen.feature.configurations.RandomFeatureConfiguration rc) {
			double rest = 1;
			for (var wp : rc.features) {
				placed(wp.feature.value(), w * wp.chance, out, depth + 1);
				rest -= wp.chance;
			}
			placed(rc.defaultFeature.value(), w * Math.max(0, rest), out, depth + 1);
		} else {
			List<net.minecraft.world.level.levelgen.feature.ConfiguredFeature<?, ?>> subs = new ArrayList<>();
			cf.getFeatures().forEach(subs::add);
			for (var s : subs) configured(s, w / subs.size(), out, depth + 1);
		}
	}

	private static final BlockState AIR = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();


	/** Receives one tree block placed by the game's decoration step. */
	public interface Sink { void put(BlockPos p, BlockState st, boolean log); }

	// Weak: placed features belong to one world's registries.
	private static final java.util.Map<PlacedFeature, Boolean> TREES = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
	private static volatile java.lang.reflect.Field STEPS;

	/** Whether a placed feature grows trees (directly or through a random selector), read with the same walk as {@link #forBiome}. */
	static boolean isTree(PlacedFeature pf) {
		return TREES.computeIfAbsent(pf, f -> {
			List<Spec> o = new ArrayList<>();
			try { placed(f, 1.0, o, 0); } catch (Throwable ignored) { }
			return !o.isEmpty();
		});
	}

	@SuppressWarnings("unchecked")
	static List<net.minecraft.world.level.biome.FeatureSorter.StepFeatureData> steps(net.minecraft.world.level.chunk.ChunkGenerator g) throws Exception {
		java.lang.reflect.Field f = STEPS;
		if (f == null) {
			// Found by type: the field is private and its name differs between mappings.
			for (java.lang.reflect.Field c : net.minecraft.world.level.chunk.ChunkGenerator.class.getDeclaredFields()) {
				if (c.getType() == java.util.function.Supplier.class) { c.setAccessible(true); f = c; break; }
			}
			STEPS = f;
		}
		return ((java.util.function.Supplier<List<net.minecraft.world.level.biome.FeatureSorter.StepFeatureData>>) f.get(g)).get();
	}

	/**
	 * Places trees exactly where the game does: vanilla's vegetal-decoration step for every chunk touching the area
	 * [x0,x1)x[z0,z1) plus one chunk around it, with vanilla's decoration and feature seeds and its own tree features,
	 * but only the features that grow trees (each feature reseeds from its own index, so skipping the rest changes
	 * nothing). The world they see is our generated ground: {@code ground} gives the first free Y of a column. Tree
	 * blocks inside the area go to {@code sink} once each, in their final state. Each chunk is decorated on its own and
	 * kept in {@code cache}, so neighbouring nodes and every detail level reuse it (trees of two chunks no longer see
	 * each other's trunks, a small difference).
	 */
	public static void place(net.minecraft.world.level.chunk.ChunkGenerator gen, long seed, Compat.BiomeSampler biomes,
							 int x0, int z0, int x1, int z1, java.util.function.IntBinaryOperator ground,
							 int seaLevel, int minY, int height, int res, java.util.Map<Long, ChunkTrees> cache, Sink sink) {
		List<net.minecraft.world.level.biome.FeatureSorter.StepFeatureData> all;
		try { all = steps(gen); } catch (Throwable t) { return; }
		int step = net.minecraft.world.level.levelgen.GenerationStep.Decoration.VEGETAL_DECORATION.ordinal();
		if (all.size() <= step) return;
		List<PlacedFeature> feats = all.get(step).features();
		boolean[] tree = new boolean[feats.size()];
		boolean any = false;
		for (int i = 0; i < tree.length; i++) any |= tree[i] = isTree(feats.get(i));
		if (!any) return;

		java.util.HashMap<Long, BlockState> placed = new java.util.HashMap<>();
		java.util.HashMap<Long, Integer> topAll = new java.util.HashMap<>();
		BlockState grass = net.minecraft.world.level.block.Blocks.GRASS_BLOCK.defaultBlockState();
		BlockState dirt = net.minecraft.world.level.block.Blocks.DIRT.defaultBlockState();
		BlockState water = net.minecraft.world.level.block.Blocks.WATER.defaultBlockState();
		java.util.function.Function<BlockPos, BlockState> at = p -> {
			BlockState s = placed.get(p.asLong());
			if (s != null) return s;
			int g = ground.applyAsInt(p.getX(), p.getZ()), y = p.getY();
			if (y < g) return y == g - 1 && g >= seaLevel ? grass : dirt;
			return y < seaLevel ? water : AIR;
		};
		net.minecraft.world.level.WorldGenLevel fake = (net.minecraft.world.level.WorldGenLevel) java.lang.reflect.Proxy.newProxyInstance(
			TreeData.class.getClassLoader(), new Class<?>[]{net.minecraft.world.level.WorldGenLevel.class}, (proxy, m, a) -> {
				// Forge runs on SRG names (m_..._), which no remapping reaches inside strings: both names are listed.
				switch (m.getName()) {
					case "getBlockState": case "m_8055_": return at.apply((BlockPos) a[0]);
					case "getFluidState": case "m_6425_": return at.apply((BlockPos) a[0]).getFluidState();
					case "isStateAtPosition": case "m_7433_": return ((java.util.function.Predicate<BlockState>) a[1]).test(at.apply((BlockPos) a[0]));
					case "isFluidAtPosition": case "m_142433_": return ((java.util.function.Predicate<net.minecraft.world.level.material.FluidState>) a[1])
						.test(at.apply((BlockPos) a[0]).getFluidState());
					case "getHeight": case "m_141928_": case "m_6924_":
						if (a == null || a.length == 0) return height;
						if (a.length == 3) return top(a[0], (Integer) a[1], (Integer) a[2], ground, seaLevel, topAll);
						break;
					case "getHeightmapPos": case "m_5452_": {
						BlockPos p = (BlockPos) a[1];
						return new BlockPos(p.getX(), top(a[0], p.getX(), p.getZ(), ground, seaLevel, topAll), p.getZ());
					}
					case "getMinY": case "getMinBuildHeight": case "m_141937_": return minY;
					case "getMaxY": return minY + height - 1;
					case "getMaxBuildHeight": case "m_151558_": return minY + height;
					case "getSeed": case "m_7328_": return seed;
					case "getBiome": case "m_204166_": { BlockPos p = (BlockPos) a[0]; return biomes.get(p.getX() >> 2, p.getY() >> 2, p.getZ() >> 2); }
					case "getNoiseBiome": case "m_203495_": return biomes.get((Integer) a[0], (Integer) a[1], (Integer) a[2]);
					case "getRandom": case "m_213780_": return RandomSource.create(seed);
					case "getGameTime": return 0L;
					case "setBlock": case "m_7731_": case "m_6933_": {
						BlockPos p = ((BlockPos) a[0]).immutable();
						BlockState s = (BlockState) a[1];
						placed.put(p.asLong(), s);
						long c = col(p.getX(), p.getZ());
						if (leafLike(s) || logLike(s)) topAll.merge(c, p.getY() + 1, Math::max);
						return true;
					}
					case "removeBlock": case "destroyBlock": case "ensureCanWrite": case "m_7471_": case "m_46961_": case "m_46953_": case "m_7740_": case "m_180807_": return true;
					case "hashCode": return System.identityHashCode(proxy);
					case "equals": return proxy == a[0];
					case "toString": return "VantageDecorationLevel";
					default: break;
				}
				Class<?> rt = m.getReturnType();
				// Side effects (block ticks, neighbour updates, sounds) mean nothing here and some need a real level.
				if (rt == void.class) return null;
				if (m.isDefault()) return java.lang.reflect.InvocationHandler.invokeDefault(proxy, m, a);
				if (rt == boolean.class) return false;
				if (rt == int.class) return 0;
				if (rt == long.class) return 0L;
				if (rt == float.class) return 0f;
				if (rt == double.class) return 0d;
				if (rt == java.util.Optional.class) return java.util.Optional.empty();
				return null;
			});

		var settings = new java.util.HashMap<Holder<Biome>, net.minecraft.world.level.biome.BiomeGenerationSettings>();
		net.minecraft.world.level.levelgen.WorldgenRandom r = new net.minecraft.world.level.levelgen.WorldgenRandom(
			new net.minecraft.world.level.levelgen.XoroshiroRandomSource(seed));
		int cx0 = Math.floorDiv(x0, 16) - 1, cx1 = Math.floorDiv(x1 - 1, 16) + 1;
		int cz0 = Math.floorDiv(z0, 16) - 1, cz1 = Math.floorDiv(z1 - 1, 16) + 1;
		java.util.HashSet<Holder<Biome>> here = new java.util.HashSet<>();
		java.util.HashSet<Long> seen = new java.util.HashSet<>();
		for (int cz = cz0; cz <= cz1; cz++) {
			for (int cx = cx0; cx <= cx1; cx++) {
				int bx = cx * 16, bz = cz * 16;
				long key = col(cx, cz);
				// Chunks outside the area only see the area's edge heights: good enough for crowns reaching in, but such a
				// result is replaced once the chunk is inside an area.
				boolean inside = bx >= x0 && bx + 16 <= x1 && bz >= z0 && bz + 16 <= z1;
				ChunkTrees ct = cache.get(key);
				if (ct == null || (inside && (!ct.exact || ct.res > res))) {
					placed.clear();
					topAll.clear();
					here.clear();
					for (int q = 0; q < 16; q++) {
						int x = bx + (q & 3) * 4 + 2, z = bz + (q >> 2) * 4 + 2;
						Holder<Biome> b = biomes.get(x >> 2, Math.max(ground.applyAsInt(x, z), seaLevel) >> 2, z >> 2);
						if (b != null) here.add(b);
					}
					long ds = r.setDecorationSeed(seed, bx, bz);
					BlockPos origin = new BlockPos(bx, minY, bz);
					for (int i = 0; i < tree.length; i++) {
						if (!tree[i]) continue;
						PlacedFeature pf = feats.get(i);
						boolean used = false;
						for (Holder<Biome> b : here) {
							if (settings.computeIfAbsent(b, gen::getBiomeGenerationSettings).hasFeature(pf)) { used = true; break; }
						}
						if (!used) continue;
						r.setFeatureSeed(ds, i, step);
						try {
							placeChecked(fake, gen, pf, r, origin);
						} catch (Throwable ignored) {
							// A modded feature that needs a real world: no trees from it rather than a broken node.
						}
					}
					ct = new ChunkTrees(placed, inside, res);
					cache.put(key, ct);
				}
				for (int i = 0; i < ct.pos.length; i++) {
					BlockPos p = BlockPos.of(ct.pos[i]);
					if (p.getX() < x0 || p.getX() >= x1 || p.getZ() < z0 || p.getZ() >= z1 || !seen.add(ct.pos[i])) continue;
					sink.put(p, ct.state[i], logLike(ct.state[i]));
				}
			}
		}
	}

	/** The tree blocks one chunk's decoration placed (logs and leaves only, leaves in one state per block). */
	public static final class ChunkTrees {
		final long[] pos;
		final BlockState[] state;
		final boolean exact;
		/** Spacing in blocks of the ground heights it stood on: a finer node redoes a coarser result. */
		final int res;

		ChunkTrees(java.util.Map<Long, BlockState> placed, boolean exact, int res) {
			this.exact = exact;
			this.res = res;
			int n = 0;
			for (BlockState s : placed.values()) if (logLike(s) || leafLike(s)) n++;
			pos = new long[n];
			state = new BlockState[n];
			int i = 0;
			for (var e : placed.entrySet()) {
				BlockState s = e.getValue();
				boolean log = logLike(s);
				if (!log && !leafLike(s)) continue;
				pos[i] = e.getKey();
				// Leaves differ only by distance/persistence states: one state per block keeps segment runs whole.
				state[i++] = log ? s : s.getBlock().defaultBlockState();
			}
		}
	}

	private static long col(int x, int z) { return ((long) x << 32) ^ (z & 0xFFFFFFFFL); }

	static boolean logLike(BlockState s) { return s.getBlock() instanceof net.minecraft.world.level.block.RotatedPillarBlock; }

	static boolean leafLike(BlockState s) {
		return s.getBlock() instanceof net.minecraft.world.level.block.LeavesBlock || s.getBlock() instanceof net.minecraft.world.level.block.HugeMushroomBlock;
	}

	/**
	 * Heightmaps as vanilla's decoration step sees them: the chunk is still at the carvers status then, so only the
	 * worldgen (_WG) heightmaps follow placed blocks; the others stay at the terrain, and trees in a dense forest all
	 * stand on the ground as in vanilla.
	 */
	private static int top(Object type, int x, int z, java.util.function.IntBinaryOperator ground, int seaLevel, java.util.Map<Long, Integer> topAll) {
		String t = ((Enum<?>) type).name();
		int g = ground.applyAsInt(x, z);
		int h = t.startsWith("OCEAN_FLOOR") ? g : Math.max(g, seaLevel);
		Integer p = t.endsWith("_WG") ? topAll.get(col(x, z)) : null;
		return p != null ? Math.max(h, p) : h;
	}

	private static void placeChecked(net.minecraft.world.level.WorldGenLevel level, net.minecraft.world.level.chunk.ChunkGenerator gen,
									 PlacedFeature pf, RandomSource r, BlockPos origin) {
		pf.placeWithBiomeCheck(level, gen, r, origin);
	}
}
