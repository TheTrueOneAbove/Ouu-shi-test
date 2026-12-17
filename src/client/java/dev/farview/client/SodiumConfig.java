package dev.farview.client;

import dev.farview.FarView;
import dev.farview.config.FarViewConfig;
import dev.farview.config.FarViewConfig.AO;
import dev.farview.config.FarViewConfig.Dropoff;
import dev.farview.config.FarViewConfig.GenDetail;
import dev.farview.config.FarViewConfig.VerticalQuality;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import net.caffeinemc.mods.sodium.api.config.ConfigEntryPoint;
import net.caffeinemc.mods.sodium.api.config.StorageEventHandler;
import net.caffeinemc.mods.sodium.api.config.option.ControlValueFormatter;
import net.caffeinemc.mods.sodium.api.config.option.OptionImpact;
import net.caffeinemc.mods.sodium.api.config.option.Range;
import net.caffeinemc.mods.sodium.api.config.structure.BooleanOptionBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.ConfigBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.EnumOptionBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.IntegerOptionBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.ModOptionsBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.OptionBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.OptionGroupBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.OptionPageBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.StatefulOptionBuilder;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/**
 * Vantage's tab in Video Settings (Sodium's settings screen), next to Iris and the rest. Only Sodium loads this
 * class (through the "sodium:config_api_user" entrypoint), so FarView still runs without Sodium.
 */
public final class SodiumConfig implements ConfigEntryPoint {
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

	private static final StorageEventHandler SAVE = () -> {
		FarView.config().save();
		FarView.reloadConfig();
	};

	private static FarViewConfig cfg() { return FarView.config(); }

	private ConfigBuilder b;

	@Override
	public void registerConfigLate(ConfigBuilder builder) {
		this.b = builder;
		ModOptionsBuilder m = builder.registerOwnModOptions().setName("Vantage")
			.setColorTheme(builder.createColorTheme().setBaseThemeRGB(0x4FA3E0))
			.setVersion(net.fabricmc.loader.api.FabricLoader.getInstance().getModContainer("farview")
				.map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("?"));
		m.addPage(page("Quality",
			group(
				enumOpt("device", "Device Preset", "Sets threads, memory, upload speed, FPS protection and quality for your "
					+ "device in one go. Potato: weakest phones. Low-end: older phones. Mid-range: most phones and laptops. "
					+ "High-end: gaming PCs. Auto picks one for your hardware.", FarViewConfig.Device.class,
					FarViewConfig.Device.AUTO, () -> FarViewConfig.Device.parse(cfg().devicePreset),
					v -> cfg().applyDevice(v), v -> v.label, OptionImpact.HIGH),
				enumOpt("lodquality", "LOD Quality", "The master detail scale. Lowest: minimal detail, best FPS. Low: better. "
					+ "Medium: balanced view and FPS. High: really good viewing. 5090: insane detail for very strong PCs. "
					+ "Sets render distance, detail distance, resolution, vertical quality and drop-off; changing one of "
					+ "those afterwards overrides it.", GenDetail.class, GenDetail.HIGH, () -> cfg().rGenDetail,
					v -> cfg().applyQuality(v), v -> v.label, OptionImpact.HIGH),
				intOpt("distance", "LOD Render Distance", "How far LOD terrain reaches, in chunks. It never goes past the "
					+ "world border when that limit is on. The top setting reaches the world border.", 16, FarViewConfig.MAX_LOD_CHUNKS, 16, 128,
					() -> cfg().lodDistanceChunks > 0 ? cfg().lodDistanceChunks : cfg().rLodDistanceBlocks / 16,
					v -> cfg().lodDistanceChunks = v,
					v -> Component.literal(v >= FarViewConfig.MAX_LOD_CHUNKS ? "World Border" : v + " chunks"), OptionImpact.HIGH)),
			group(
				boolOpt("autogen", "Auto-Generate LODs", "On: unexplored terrain is generated as you move. Off: only saved LODs "
					+ "and LODs from chunks you load are shown (best for performance).", true,
					() -> cfg().generator, v -> cfg().generator = v)),
			group(
				enumOpt("dropoff", "Detail Drop-off", "How quickly detail falls off with distance. Higher keeps fine "
					+ "detail further away.", Dropoff.class, Dropoff.MEDIUM, () -> cfg().rDropoff,
					v -> cfg().dropoff = v.name(), v -> v.label, OptionImpact.HIGH),
				intOpt("detail", "Detail Distance", "LODs within this many chunks get the best detail allowed; past it detail drops "
					+ "step by step. Adaptive Quality protects FPS.", 4, 256, 2, 24,
					() -> cfg().rDetailDistance / 16, v -> cfg().detailDistance = v * 16,
					v -> Component.literal(v + " chunks"), OptionImpact.HIGH),
				enumOpt("hres", "Max Horizontal Resolution", "Finest LOD block size. 1 block is sharpest and the "
					+ "most expensive.", Res.class, Res.ONE, () -> res(cfg().rMinLevel),
					v -> cfg().horizontalResolution = v.blocks, v -> v.label, OptionImpact.HIGH),
				enumOpt("vertical", "Vertical Quality", "How many layers each column keeps (overhangs, caves, floating "
					+ "islands).", VerticalQuality.class, VerticalQuality.MEDIUM, () -> cfg().rVertical,
					v -> cfg().verticalQuality = v.name(), v -> v.label, OptionImpact.MEDIUM))));
		m.addPage(page("Look",
			group(
				boolOpt("enabled", "LODs Enabled", "Master switch for all far terrain.", true, () -> cfg().enabled, v -> cfg().enabled = v),
				boolOpt("water", "Transparent Water", "See the sea floor through LOD water.", true,
					() -> cfg().transparentWater, v -> cfg().transparentWater = v),
				boolOpt("packwater", "Shader Pack Water", "With a shader pack: On uses the pack's water (waves, reflections) on "
					+ "LOD water and tints the sea floor by depth. Off draws plain LOD water using Water Opacity.", true,
					() -> cfg().packWater, v -> cfg().packWater = v),
				intOpt("wopacity", "Water Opacity", "How see-through LOD water is.", 10, 100, 5, 73,
					() -> Math.round(cfg().rWaterOpacity * 100), v -> cfg().waterOpacity = v, v -> Component.literal(v + "%"), null),
				intOpt("texture", "Block Textures", "How strongly real block textures show on LODs.", 0, 200, 10, 100,
					() -> Math.round(cfg().rTextureStrength * 100), v -> cfg().lodTexture = v,
					v -> Component.literal(v + "%"), null),
				enumOpt("ao", "Ambient Occlusion", "Soft contact shadow where walls meet the ground. Off is free; Low is cheap; "
					+ "High is the most detailed.", AO.class, AO.LOW, () -> cfg().rAO, v -> cfg().ambientOcclusion = v.name(),
					v -> v.label, OptionImpact.LOW)),
			group(
				boolOpt("shadows", "LOD Shadows", "Let LODs cast shadows in shader packs (needs Iris).", true,
					() -> cfg().lodShadows, v -> cfg().lodShadows = v),
				boolOpt("lodfog", "LOD Fog", "Distance fog over the far LODs, like Distant Horizons. Off: no distance fog. "
					+ "Shader packs draw their own fog.", true, () -> cfg().lodFog, v -> cfg().lodFog = v),
				intOpt("fogstart", "Fog Start", "Where LOD fog begins, in percent of the LOD distance.", 0, 95, 5, 80,
					() -> cfg().fogStart, v -> cfg().fogStart = v, v -> Component.literal(v + "%"), null),
				boolOpt("zoom", "Zoom Detail", "More LOD detail while zoomed in (Zoomify, OptiFine zoom).", true,
					() -> cfg().zoomDetail, v -> cfg().zoomDetail = v),
				boolOpt("framegen", "Frame Generation", "Experimental, 26.3 only. Shows an extra predicted frame between real "
					+ "frames for smoother turning. Best with VSync on and FPS under half your refresh rate. Moving things "
					+ "don't get in-between frames.", false, () -> cfg().frameGeneration, v -> cfg().frameGeneration = v))));
		m.addPage(page("Seed Generation",
			group(
				boolOpt("lighting", "LOD Lighting", "LODs react to light: torches, lanterns, lava and glowstone glow in the "
					+ "distance and the light they cast shows on far terrain (needs the chunk to have been loaded once). "
					+ "Works with Scalable Lux and Starlight.", true, () -> cfg().lodLighting, v -> cfg().lodLighting = v),
				boolOpt("thin", "Skip Thin Blocks", "Leaves fences, bamboo, panes, ladders, doors and similar blocks out of "
					+ "LODs; they only show as real blocks up close.", true, () -> cfg().skipThinBlocks, v -> cfg().skipThinBlocks = v),
				boolOpt("autoseed", "Fetch Server Seed", "On servers, asks the server for its seed with /seed (once) so LODs can "
					+ "generate far beyond what you have loaded. Needs permission to run /seed.", true,
					() -> cfg().autoSeed, v -> cfg().autoSeed = v),
				boolOpt("border", "Limit to World Border", "LODs never extend past the world border.", true,
					() -> cfg().limitToWorldBorder, v -> cfg().limitToWorldBorder = v),
				boolOpt("trees", "Fake Trees", "Grows trees in generated terrain with the game's own tree shapes.", true,
					() -> cfg().fakeTrees, v -> cfg().fakeTrees = v),
				boolOpt("caves", "Cave Culling", "Fills underground air pockets so they cost no triangles.", true,
					() -> cfg().caveCulling, v -> cfg().caveCulling = v))));
		m.addPage(page("Performance",
			group(
				intOpt("workers", "Worker Threads", "Background threads for generation and meshing.", 1,
					Math.max(2, Runtime.getRuntime().availableProcessors()), 1, 3, () -> cfg().rWorkers,
					v -> cfg().workerThreads = v, v -> Component.literal(Integer.toString(v)), null),
				intOpt("upload", "Upload Per Frame", "Max new LOD geometry sent to the GPU each frame. Higher loads faster.",
					128, 16384, 128, 1536, () -> (int) (cfg().rUploadBudget / 1024), v -> cfg().uploadBudgetKb = v,
					v -> Component.literal(v + " KB"), null),
				intOpt("gpumem", "GPU Memory Cap", "Most GPU memory LOD geometry may use.", 64, 4096, 64, 384,
					() -> (int) (cfg().rMaxGpuBytes >> 20), v -> cfg().maxGpuMemoryMb = v,
					v -> Component.literal(v + " MB"), null),
				intOpt("ram", "Memory Limit", "Most RAM LOD data may keep. Far, off-screen LODs are freed first when it is "
					+ "full. Auto matches the GPU Memory Cap.", 0, 4096, 64, 0,
					() -> Math.max(0, cfg().maxRamMb), v -> cfg().maxRamMb = v == 0 ? -1 : v,
					v -> v == 0 ? Component.literal("Auto") : Component.literal(v + " MB"), null),
				intOpt("throttle", "Pause Work Above", "Background work pauses while frames take longer than this. 0 = never.",
					0, 60, 1, 0, () -> cfg().rThrottleMs, v -> cfg().throttleFrameMs = v,
					v -> v == 0 ? Component.literal("Never") : Component.literal(v + " ms"), null),
				boolOpt("adaptive", "Adaptive Quality", "Lowers LOD detail automatically when FPS drops below the target.", true,
					() -> cfg().adaptiveQuality, v -> cfg().adaptiveQuality = v),
				intOpt("fps", "Target FPS", "Frame rate Adaptive Quality aims for.", 20, 360, 5, 120,
					() -> cfg().targetFps, v -> cfg().targetFps = v, v -> Component.literal(v + " fps"), null),
				boolOpt("indirect", "GPU Multi-draw", "Draws all LODs in a few GPU calls when supported. Turn off if a "
					+ "phone driver shows glitches.", true, () -> cfg().allowIndirectDraw, v -> cfg().allowIndirectDraw = v))));
	}

	private static Res res(int minLevel) {
		int blocks = 1 << Math.clamp(minLevel, 0, 4);
		for (Res r : Res.values()) if (r.blocks == blocks) return r;
		return Res.ONE;
	}

	private OptionPageBuilder page(String name, OptionGroupBuilder... groups) {
		OptionPageBuilder p = b.createOptionPage().setName(Component.literal(name));
		for (OptionGroupBuilder g : groups) p.addOptionGroup(g);
		return p;
	}

	private OptionGroupBuilder group(OptionBuilder... options) {
		OptionGroupBuilder g = b.createOptionGroup();
		for (OptionBuilder o : options) g.addOption(o);
		return g;
	}

	private static void common(StatefulOptionBuilder<?> o, String name, String tip, OptionImpact impact) {
		o.setName(Component.literal(name));
		o.setTooltip(Component.literal(tip));
		if (impact != null) o.setImpact(impact);
		o.setStorageHandler(SAVE);
	}

	private OptionBuilder boolOpt(String id, String name, String tip, boolean def, Supplier<Boolean> get, Consumer<Boolean> set) {
		BooleanOptionBuilder o = b.createBooleanOption(Identifier.fromNamespaceAndPath("farview", id));
		o.setDefaultValue(def);
		common(o, name, tip, null);
		o.setBinding(set, get);
		return o;
	}

	private OptionBuilder intOpt(String id, String name, String tip, int min, int max, int step, int def,
			Supplier<Integer> get, Consumer<Integer> set, java.util.function.IntFunction<Component> fmt, OptionImpact impact) {
		IntegerOptionBuilder o = b.createIntegerOption(Identifier.fromNamespaceAndPath("farview", id));
		o.setRange(new Range(min, max, step));
		o.setDefaultValue(def);
		ControlValueFormatter f = fmt::apply;
		o.setValueFormatter(f);
		common(o, name, tip, impact);
		o.setBinding(set, () -> Math.clamp(get.get(), min, max));
		return o;
	}

	private <E extends Enum<E>> OptionBuilder enumOpt(String id, String name, String tip, Class<E> type, E def,
			Supplier<E> get, Consumer<E> set, Function<E, String> label, OptionImpact impact) {
		EnumOptionBuilder<E> o = b.createEnumOption(Identifier.fromNamespaceAndPath("farview", id), type);
		o.setDefaultValue(def);
		o.setElementNameProvider(e -> Component.literal(label.apply(e)));
		common(o, name, tip, impact);
		o.setBinding(set, get);
		return o;
	}
}
