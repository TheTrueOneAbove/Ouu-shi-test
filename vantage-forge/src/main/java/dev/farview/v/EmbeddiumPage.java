package dev.farview.v;

import com.google.common.collect.ImmutableList;
import dev.farview.FarView;
import dev.farview.config.FarViewConfig;
import dev.farview.config.FarViewConfig.AO;
import dev.farview.config.FarViewConfig.Dropoff;
import dev.farview.config.FarViewConfig.GenDetail;
import dev.farview.config.FarViewConfig.VerticalQuality;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;
import me.jellysquid.mods.sodium.client.gui.options.Option;
import me.jellysquid.mods.sodium.client.gui.options.OptionGroup;
import me.jellysquid.mods.sodium.client.gui.options.OptionImpact;
import me.jellysquid.mods.sodium.client.gui.options.OptionImpl;
import me.jellysquid.mods.sodium.client.gui.options.OptionPage;
import me.jellysquid.mods.sodium.client.gui.options.control.CyclingControl;
import me.jellysquid.mods.sodium.client.gui.options.control.SliderControl;
import me.jellysquid.mods.sodium.client.gui.options.control.TickBoxControl;
import me.jellysquid.mods.sodium.client.gui.options.storage.OptionStorage;
import net.minecraft.network.chat.Component;

/**
 * Vantage's tab in Video Settings (Embeddium's settings screen). Only loaded when Embeddium is installed.
 */
public final class EmbeddiumPage {
	private EmbeddiumPage() {}

	public static void register() {
		org.embeddedt.embeddium.api.OptionGUIConstructionEvent.BUS.addListener(e -> e.addPage(build()));
	}

	/** Horizontal resolution choices. */
	public enum Res {
		ONE(1, "1 block"), TWO(2, "2 blocks"), FOUR(4, "4 blocks"), EIGHT(8, "8 blocks"), SIXTEEN(16, "16 blocks");

		final int blocks;
		final String label;

		Res(int blocks, String label) {
			this.blocks = blocks;
			this.label = label;
		}
	}

	private static final OptionStorage<FarViewConfig> STORAGE = new OptionStorage<>() {
		@Override public FarViewConfig getData() { return FarView.config(); }
		@Override public void save() {
			FarView.config().save();
			FarView.reloadConfig();
		}
	};

	private static Res res(int minLevel) {
		int blocks = 1 << net.minecraft.util.Mth.clamp(minLevel, 0, 4);
		for (Res r : Res.values()) if (r.blocks == blocks) return r;
		return Res.ONE;
	}

	private static FarViewConfig cfg() { return FarView.config(); }

	private static OptionPage build() {
		List<OptionGroup> groups = new ArrayList<>();
		groups.add(group(
			enumOpt("Device Preset", "Sets threads, memory, upload speed, FPS protection and quality for your device in one go. Potato: weakest phones. Low-end: older phones. Mid-range: most phones and laptops. High-end: gaming PCs. Auto picks one for your hardware.",
				FarViewConfig.Device.class, () -> FarViewConfig.Device.parse(cfg().devicePreset), v -> cfg().applyDevice(v), v -> v.label, OptionImpact.HIGH),
			enumOpt("LOD Quality", "Master detail scale. Lowest: minimal detail, best FPS. Low: better. Medium: balanced view and FPS. High: really good viewing. 5090: insane detail for very strong PCs. Changing a setting below afterwards overrides it.",
				GenDetail.class, () -> cfg().rGenDetail, v -> cfg().applyQuality(v), v -> v.label, OptionImpact.HIGH),
			intOpt("LOD Render Distance", "How far LOD terrain reaches, in chunks. Never past the world border when that limit is on. The top setting reaches the world border.", 16, dev.farview.config.FarViewConfig.MAX_LOD_CHUNKS, 16,
				() -> cfg().lodDistanceChunks > 0 ? cfg().lodDistanceChunks : cfg().rLodDistanceBlocks / 16,
				v -> cfg().lodDistanceChunks = v,
				v -> Component.literal(v >= dev.farview.config.FarViewConfig.MAX_LOD_CHUNKS ? "World Border" : v + " chunks"), OptionImpact.HIGH)));
		groups.add(group(
			boolOpt("Auto-Generate LODs", "On: unexplored terrain is generated as you move. Off: only saved LODs and LODs from chunks you load are shown.",
				() -> cfg().generator, v -> cfg().generator = v),
			boolOpt("LODs Enabled", "Master switch for all far terrain.", () -> cfg().enabled, v -> cfg().enabled = v)));
		groups.add(group(
			enumOpt("Detail Drop-off", "How quickly detail falls off with distance.", Dropoff.class, () -> cfg().rDropoff,
				v -> cfg().dropoff = v.name(), v -> v.label, OptionImpact.HIGH),
			intOpt("Detail Distance", "LODs within this many chunks get the best detail allowed; past it detail drops step by step.", 4, 256, 2,
				() -> cfg().rDetailDistance / 16, v -> cfg().detailDistance = v * 16, v -> Component.literal(v + " chunks"), OptionImpact.HIGH),
			enumOpt("Max Horizontal Resolution", "Finest LOD block size. 1 block is sharpest and the most expensive.", Res.class,
				() -> res(cfg().rMinLevel), v -> cfg().horizontalResolution = v.blocks, v -> v.label, OptionImpact.HIGH),
			enumOpt("Vertical Quality", "How many layers each column keeps (overhangs, caves, floating islands).", VerticalQuality.class,
				() -> cfg().rVertical, v -> cfg().verticalQuality = v.name(), v -> v.label, OptionImpact.MEDIUM)));
		groups.add(group(
			boolOpt("Transparent Water", "See the sea floor through LOD water.", () -> cfg().transparentWater, v -> cfg().transparentWater = v),
			intOpt("Water Opacity", "How see-through LOD water is.", 10, 100, 5, () -> Math.round(cfg().rWaterOpacity * 100),
				v -> cfg().waterOpacity = v, v -> Component.literal(v + "%"), null),
			intOpt("Block Textures", "How strongly real block textures show on LODs.", 0, 200, 10, () -> Math.round(cfg().rTextureStrength * 100),
				v -> cfg().lodTexture = v, v -> Component.literal(v + "%"), null),
			enumOpt("Ambient Occlusion", "Soft contact shadow where walls meet the ground. Off is free; Low is cheap; High is the most detailed.",
				AO.class, () -> cfg().rAO, v -> cfg().ambientOcclusion = v.name(), v -> v.label, OptionImpact.LOW),
			boolOpt("LOD Fog", "Distance fog over the far LODs, like Distant Horizons. Off: no distance fog. Shader packs draw their own fog.",
				() -> cfg().lodFog, v -> cfg().lodFog = v),
			intOpt("Fog Start", "Where LOD fog begins, in percent of the LOD distance.", 0, 95, 5, () -> cfg().fogStart,
				v -> cfg().fogStart = v, v -> Component.literal(v + "%"), null),
			boolOpt("Zoom Detail", "More LOD detail while zoomed in.", () -> cfg().zoomDetail, v -> cfg().zoomDetail = v)));
		groups.add(group(
			boolOpt("LOD Lighting", "LODs react to light: torches, lanterns, lava and glowstone glow in the distance and the light they cast shows on far terrain. Works with Scalable Lux and Starlight.",
				() -> cfg().lodLighting, v -> cfg().lodLighting = v),
			boolOpt("Skip Thin Blocks", "Leaves fences, bamboo, panes, ladders, doors and similar blocks out of LODs.",
				() -> cfg().skipThinBlocks, v -> cfg().skipThinBlocks = v),
			boolOpt("Fetch Server Seed", "On servers, asks the server for its seed with /seed (once) so LODs can generate far beyond what you have loaded.",
				() -> cfg().autoSeed, v -> cfg().autoSeed = v),
			boolOpt("Limit to World Border", "LODs never extend past the world border.", () -> cfg().limitToWorldBorder, v -> cfg().limitToWorldBorder = v),
			boolOpt("Fake Trees", "Grows trees in generated terrain with the game's own tree shapes.", () -> cfg().fakeTrees, v -> cfg().fakeTrees = v),
			boolOpt("Cave Culling", "Fills underground air pockets so they cost no triangles.", () -> cfg().caveCulling, v -> cfg().caveCulling = v)));
		groups.add(group(
			intOpt("Worker Threads", "Background threads for generation and meshing.", 1, Math.max(2, Runtime.getRuntime().availableProcessors()), 1,
				() -> cfg().rWorkers, v -> cfg().workerThreads = v, v -> Component.literal(Integer.toString(v)), null),
			intOpt("Upload Per Frame", "Max new LOD geometry sent to the GPU each frame.", 128, 16384, 128,
				() -> (int) (cfg().rUploadBudget / 1024), v -> cfg().uploadBudgetKb = v, v -> Component.literal(v + " KB"), null),
			intOpt("GPU Memory Cap", "Most GPU memory LOD geometry may use.", 64, 4096, 64,
				() -> (int) (cfg().rMaxGpuBytes >> 20), v -> cfg().maxGpuMemoryMb = v, v -> Component.literal(v + " MB"), null),
			intOpt("Memory Limit", "Most RAM LOD data may keep; far, off-screen LODs are freed first. 0 = Auto (matches the GPU Memory Cap).", 0, 4096, 64,
				() -> Math.max(0, cfg().maxRamMb), v -> cfg().maxRamMb = v == 0 ? -1 : v,
				v -> v == 0 ? Component.literal("Auto") : Component.literal(v + " MB"), null),
			intOpt("Pause Work Above", "Background work pauses while frames take longer than this. 0 = never.", 0, 60, 1,
				() -> cfg().rThrottleMs, v -> cfg().throttleFrameMs = v,
				v -> v == 0 ? Component.literal("Never") : Component.literal(v + " ms"), null),
			boolOpt("Adaptive Quality", "Lowers LOD detail automatically when FPS drops below the target.", () -> cfg().adaptiveQuality, v -> cfg().adaptiveQuality = v),
			intOpt("Target FPS", "Frame rate Adaptive Quality aims for.", 20, 360, 5, () -> cfg().targetFps, v -> cfg().targetFps = v,
				v -> Component.literal(v + " fps"), null)));
		return new OptionPage(Component.literal("Vantage"), ImmutableList.copyOf(groups));
	}

	private static OptionGroup group(Option<?>... options) {
		OptionGroup.Builder g = OptionGroup.createBuilder();
		for (Option<?> o : options) g.add(o);
		return g.build();
	}

	private static Option<Boolean> boolOpt(String name, String tip, Supplier<Boolean> get, java.util.function.Consumer<Boolean> set) {
		return OptionImpl.createBuilder(Boolean.class, STORAGE)
			.setName(Component.literal(name)).setTooltip(Component.literal(tip))
			.setControl(TickBoxControl::new)
			.setBinding((s, v) -> set.accept(v), s -> get.get())
			.build();
	}

	private static Option<Integer> intOpt(String name, String tip, int min, int max, int step, Supplier<Integer> get,
			java.util.function.Consumer<Integer> set, java.util.function.IntFunction<Component> fmt, OptionImpact impact) {
		OptionImpl.Builder<FarViewConfig, Integer> b = OptionImpl.createBuilder(Integer.class, STORAGE)
			.setName(Component.literal(name)).setTooltip(Component.literal(tip))
			.setControl(o -> new SliderControl(o, min, max, step, fmt::apply))
			.setBinding((s, v) -> set.accept(v), s -> net.minecraft.util.Mth.clamp(get.get(), min, max));
		if (impact != null) b.setImpact(impact);
		return b.build();
	}

	private static <E extends Enum<E>> Option<E> enumOpt(String name, String tip, Class<E> type, Supplier<E> get,
			java.util.function.Consumer<E> set, Function<E, String> label, OptionImpact impact) {
		Component[] names = new Component[type.getEnumConstants().length];
		for (int i = 0; i < names.length; i++) names[i] = Component.literal(label.apply(type.getEnumConstants()[i]));
		OptionImpl.Builder<FarViewConfig, E> b = OptionImpl.createBuilder(type, STORAGE)
			.setName(Component.literal(name)).setTooltip(Component.literal(tip))
			.setControl(o -> new CyclingControl<>(o, type, names))
			.setBinding((s, v) -> set.accept(v), s -> get.get());
		if (impact != null) b.setImpact(impact);
		return b.build();
	}
}
