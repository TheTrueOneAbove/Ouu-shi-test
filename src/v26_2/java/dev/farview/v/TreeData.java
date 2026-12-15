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

	// Weak keys: biomes from a closed world (old registries) must not be kept alive.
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
			BlockState leaves = state(() -> t.foliageProvider.getState(null, RND, ORIGIN), net.minecraft.world.level.block.Blocks.OAK_LEAVES.defaultBlockState());
			BlockState log = state(() -> t.trunkProvider.getState(null, RND, ORIGIN), net.minecraft.world.level.block.Blocks.OAK_LOG.defaultBlockState());
			int r = Math.max(1, t.foliagePlacer.foliageRadius(RND, 5));
			out.add(new Spec(w, leaves, log, r, t.trunkPlacer::getTreeHeight, t));
		} else if (cfg instanceof net.minecraft.world.level.levelgen.feature.configurations.RandomFeatureConfiguration rc) {
			double rest = 1;
			for (var wp : rc.features()) {
				placed(wp.feature().value(), w * wp.chance(), out, depth + 1);
				rest -= wp.chance();
			}
			placed(rc.defaultFeature().value(), w * Math.max(0, rest), out, depth + 1);
		} else {
			List<net.minecraft.world.level.levelgen.feature.ConfiguredFeature<?, ?>> subs = new ArrayList<>();
			cf.getSubFeatures().forEach(h -> subs.add(h.value()));
			for (var s : subs) configured(s, w / subs.size(), out, depth + 1);
		}
	}

	private static final BlockState AIR = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();

	/**
	 * A stand-in world for vanilla's tree placers: everything is air, so a tree grows exactly as the game would grow
	 * it in open ground. Only the few read methods placers use answer; anything else returns a neutral default.
	 */
	private static final net.minecraft.world.level.WorldGenLevel FAKE = (net.minecraft.world.level.WorldGenLevel) java.lang.reflect.Proxy.newProxyInstance(
		TreeData.class.getClassLoader(), new Class<?>[]{net.minecraft.world.level.WorldGenLevel.class}, (proxy, m, a) -> {
			Class<?> rt = m.getReturnType();
			switch (m.getName()) {
				case "isStateAtPosition": return ((java.util.function.Predicate<BlockState>) a[1]).test(AIR);
				case "isFluidAtPosition": return ((java.util.function.Predicate<net.minecraft.world.level.material.FluidState>) a[1])
					.test(net.minecraft.world.level.material.Fluids.EMPTY.defaultFluidState());
				case "getBlockState": return AIR;
				case "getFluidState": return net.minecraft.world.level.material.Fluids.EMPTY.defaultFluidState();
				case "getHeightmapPos": return a[1];
				case "getMinY": return -4096;
				case "getMaxY": return 4096;
				case "getHeight": if (a == null || a.length == 0) return 8192; break;
				case "hashCode": return System.identityHashCode(proxy);
				case "equals": return proxy == a[0];
				case "toString": return "VantageTreeLevel";
				default: break;
			}
			if (rt == boolean.class) return false;
			if (rt == int.class) return 0;
			if (rt == long.class) return 0L;
			if (rt == float.class) return 0f;
			if (rt == double.class) return 0d;
			if (rt == java.util.Optional.class) return java.util.Optional.empty();
			return null;
		});

	/**
	 * Grows one tree with the game's own trunk and foliage placers (what vanilla's TreeFeature runs), so its shape and
	 * height are exactly vanilla's. Blocks below {@code base} (dirt under the trunk) are left out. A modded placer that
	 * fails leaves the tree out instead of breaking generation.
	 */
	@SuppressWarnings("unchecked")
	public static void grow(Spec sp, RandomSource r, BlockPos base, java.util.function.BiConsumer<BlockPos, BlockState> logs,
							java.util.function.BiConsumer<BlockPos, BlockState> leaves) {
		try {
			var t = (net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration) sp.tree();
			int h = t.trunkPlacer.getTreeHeight(r);
			int fh = t.foliagePlacer.foliageHeight(r, h, t);
			int fr = t.foliagePlacer.foliageRadius(r, h - fh);
			java.util.HashSet<BlockPos> set = new java.util.HashSet<>();
			var fs = new net.minecraft.world.level.levelgen.feature.foliageplacers.FoliagePlacer.FoliageSetter() {
				@Override public void set(BlockPos p, BlockState s) { BlockPos q = p.immutable(); if (q.getY() >= base.getY() && set.add(q)) leaves.accept(q, s); }
				@Override public boolean isSet(BlockPos p) { return set.contains(p); }
			};
			var atts = t.trunkPlacer.placeTrunk(FAKE, (p, s) -> { if (p.getY() >= base.getY()) logs.accept(p.immutable(), s); }, r, h, base, t);
			for (var att : atts) t.foliagePlacer.createFoliage(FAKE, fs, r, t, h, att, fh, fr);
		} catch (Throwable ignored) {
			// Unknown or modded placer: no tree here rather than a broken node.
		}
	}
}
