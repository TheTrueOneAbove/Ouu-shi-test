package dev.farview.client;

import dev.farview.FarView;
import dev.farview.config.FarViewConfig;
import dev.farview.core.LodWorld;
import dev.farview.platform.DeviceProfile;
import dev.farview.render.LodRenderer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * FarView settings, organised in tabs like Distant Horizons' menu. Edits a copy of the config; Done saves
 * it and applies it immediately, Cancel discards it.
 */
public final class FarViewScreen extends Screen {
	private enum Tab {
		GRAPHICS("Graphics"), GENERATION("Generation"), PERFORMANCE("Performance");

		final String label;

		Tab(String label) { this.label = label; }
	}

	private final @Nullable Screen parent;
	private final FarViewConfig cfg;
	private Tab tab = Tab.GRAPHICS;
	private boolean purgeArmed;

	public FarViewScreen(@Nullable Screen parent) {
		super(Component.literal("FarView LOD Settings"));
		this.parent = parent;
		this.cfg = FarViewConfig.load();
	}

	@Override
	protected void init() {
		cfg.resolve(DeviceProfile.get()); // so "Preset (...)" labels show what the current preset picks
		int cx = this.width / 2;
		int top = 30;

		// Tab bar
		int tabW = Math.min(100, (this.width - 20) / 3);
		Tab[] tabs = Tab.values();
		for (int i = 0; i < tabs.length; i++) {
			Tab t = tabs[i];
			Button b = Button.builder(Component.literal(t == tab ? "[ " + t.label + " ]" : t.label), btn -> {
				tab = t;
				rebuildWidgets();
			}).bounds(cx - tabW * 3 / 2 + i * tabW, top, tabW - 2, 20).build();
			b.active = t != tab;
			addRenderableWidget(b);
		}

		List<AbstractWidget> opts = new ArrayList<>();
		switch (tab) {
			case GRAPHICS -> {
				FarViewConfig.Quality q = FarViewConfig.Quality.parse(cfg.quality);
				opts.add(Button.builder(Component.literal("Quality: " + q.label + (cfg.customized() ? " (custom)" : "")), b -> {
					FarViewConfig.Quality[] all = FarViewConfig.Quality.values();
					// Clicking a customized preset first resets it; after that it moves on to the next one.
					cfg.applyPreset(cfg.customized() ? q : all[(q.ordinal() + 1) % all.length]);
					rebuildWidgets();
				}).tooltip(Tooltip.create(Component.literal(
					"Low / Medium / High / Extreme, or Auto (tuned for this device). Sets distance, detail, texture and shading; "
						+ "changing one of those afterwards makes it Custom."))).build());
				opts.add(toggle("LODs enabled", cfg.enabled, v -> cfg.enabled = v,
					"Master switch for all far terrain."));
				opts.add(slider("LOD distance", 16, 1024, 16, true, "chunks",
					() -> cfg.lodDistanceChunks, v -> cfg.lodDistanceChunks = v,
					"How far LOD terrain reaches. Auto picks a value for this device."));
				opts.add(slider("Full-detail radius", 64, 1024, 32, true, "blocks",
					() -> cfg.detailDistance, v -> cfg.detailDistance = v,
					"Distance with 1-block detail. Detail halves each time this distance doubles."));
				opts.add(choice("Vertical quality", FarViewConfig.VerticalQuality.values(), cfg.rVertical,
					v -> v.label, cfg.verticalQuality, v -> cfg.verticalQuality = v,
					"Layers kept per column (overhangs, caves, floating islands). Heightmap = only the surface, "
						+ "Pixel art = every layer at every distance. Lower is faster."));
				opts.add(choice("Detail drop-off", FarViewConfig.Dropoff.values(), cfg.rDropoff,
					v -> v.label, cfg.dropoff, v -> cfg.dropoff = v,
					"How quickly LOD detail falls off with distance. Higher keeps fine detail further out, but costs more."));
				opts.add(choice("Horizontal resolution", HRES, hresLabel(1 << cfg.rMinLevel),
					v -> v, cfg.horizontalResolution > 0 ? hresLabel(cfg.horizontalResolution) : "",
					v -> cfg.horizontalResolution = v.isEmpty() ? -1 : Integer.parseInt(v.split(" ")[0]),
					"Finest LOD detail: one LOD column per 1, 2, 4, 8 or 16 blocks. Larger is faster and uses less memory."));
				opts.add(slider("Block texture", 0, 200, 10, true, "%",
					() -> cfg.lodTexture, v -> cfg.lodTexture = v,
					"Per-block colour variation, like a blurred block texture. Costs almost nothing. 0 = flat colours."));
				opts.add(slider("Shading", 0, 100, 10, true, "%",
					() -> cfg.shading, v -> cfg.shading = v,
					"Soft shadow where walls meet the ground, on top of the per-side lighting."));
				opts.add(toggle("Transparent water", cfg.transparentWater, v -> cfg.transparentWater = v,
					"See the sea floor through LOD water, like real water."));
				opts.add(slider("Water opacity", 10, 100, 5, true, "%",
					() -> cfg.waterOpacity, v -> cfg.waterOpacity = v,
					"How see-through LOD water is. Auto matches the real water texture (resource packs included)."));
				opts.add(toggle("Extend fog to LOD edge", cfg.extendFog, v -> cfg.extendFog = v,
					"Moves the distance fog out to the end of the LODs."));
				opts.add(toggle("Cave culling", cfg.caveCulling, v -> cfg.caveCulling = v,
					"Fills underground air pockets so they cost no triangles."));
			}
			case GENERATION -> {
				opts.add(toggle("Generate unexplored terrain", cfg.generator, v -> cfg.generator = v,
					"Builds LODs for land you have not visited from the world generator (singleplayer)."));
				opts.add(toggle("Fake trees", cfg.fakeTrees, v -> cfg.fakeTrees = v,
					"Adds simplified tree canopies to generated forests."));
				opts.add(Button.builder(Component.literal(purgeArmed ? "Click again to delete stored LODs" : "Delete stored LODs (this dimension)"), b -> {
					if (!purgeArmed) {
						purgeArmed = true;
						rebuildWidgets();
					} else {
						purgeArmed = false;
						FarView.purge();
						rebuildWidgets();
					}
				}).tooltip(Tooltip.create(Component.literal("Removes saved LOD data so it is rebuilt from scratch."))).build());
			}
			case PERFORMANCE -> {
				opts.add(slider("Worker threads", 1, Math.max(2, Runtime.getRuntime().availableProcessors()), 1, true, "",
					() -> cfg.workerThreads, v -> cfg.workerThreads = v,
					"Background threads for generation and meshing."));
				opts.add(slider("Upload per frame", 128, 16384, 128, true, "KB",
					() -> cfg.uploadBudgetKb, v -> cfg.uploadBudgetKb = v,
					"Max new LOD geometry sent to the GPU each frame. Lower = smoother, higher = faster loading."));
				opts.add(slider("GPU memory cap", 64, 4096, 64, true, "MB",
					() -> cfg.maxGpuMemoryMb, v -> cfg.maxGpuMemoryMb = v,
					"Most GPU memory LOD geometry may use."));
				opts.add(slider("Pause work above", 0, 60, 1, true, "ms",
					() -> cfg.throttleFrameMs, v -> cfg.throttleFrameMs = v,
					"Background work pauses while frames take longer than this. 0 = never pause."));
				opts.add(toggle("GPU multi-draw", cfg.allowIndirectDraw, v -> cfg.allowIndirectDraw = v,
					"Draws all LODs in a few GPU calls when supported. Turn off if a phone driver shows glitches."));
			}
		}

		// Two columns of options
		int colW = Math.min(200, (this.width - 30) / 2);
		int y0 = top + 28;
		int rows = (opts.size() + 1) / 2;
		// Squeeze rows on short screens (phones at a large GUI scale) so nothing hides behind the footer.
		int rowH = Math.max(18, Math.min(24, (this.height - 30 - y0) / Math.max(1, rows)));
		int btnH = Math.min(20, rowH - 2);
		for (int i = 0; i < opts.size(); i++) {
			AbstractWidget w = opts.get(i);
			int col = i & 1, row = i >> 1;
			w.setX(col == 0 ? cx - colW - 4 : cx + 4);
			w.setY(y0 + row * rowH);
			w.setWidth(colW);
			w.setHeight(btnH);
			addRenderableWidget(w);
		}

		// Footer
		int by = this.height - 26;
		addRenderableWidget(Button.builder(Component.literal("Reset to auto"), b -> {
			FarViewConfig d = new FarViewConfig();
			d.enabled = cfg.enabled;
			copy(d, cfg);
			rebuildWidgets();
		}).bounds(cx - 154, by, 100, 20).build());
		addRenderableWidget(Button.builder(Component.literal("Cancel"), b -> close()).bounds(cx - 50, by, 100, 20).build());
		addRenderableWidget(Button.builder(Component.literal("Done"), b -> {
			cfg.save();
			FarView.reloadConfig();
			close();
		}).bounds(cx + 54, by, 100, 20).build());
	}

	private static void copy(FarViewConfig from, FarViewConfig to) {
		to.enabled = from.enabled;
		to.quality = from.quality;
		to.lodTexture = from.lodTexture;
		to.shading = from.shading;
		to.transparentWater = from.transparentWater;
		to.waterOpacity = from.waterOpacity;
		to.lodDistanceChunks = from.lodDistanceChunks;
		to.detailDistance = from.detailDistance;
		to.generator = from.generator;
		to.fakeTrees = from.fakeTrees;
		to.caveCulling = from.caveCulling;
		to.workerThreads = from.workerThreads;
		to.uploadBudgetKb = from.uploadBudgetKb;
		to.maxGpuMemoryMb = from.maxGpuMemoryMb;
		to.verticalQuality = from.verticalQuality;
		to.dropoff = from.dropoff;
		to.horizontalResolution = from.horizontalResolution;
		to.extendFog = from.extendFog;
		to.throttleFrameMs = from.throttleFrameMs;
		to.allowIndirectDraw = from.allowIndirectDraw;
	}

	private void close() {
		this.minecraft.gui.setScreen(parent);
	}

	@Override
	public void onClose() {
		close();
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
		super.extractRenderState(graphics, mouseX, mouseY, a);
		graphics.centeredText(this.font, "FarView LOD Settings", this.width / 2, 8, 0xFFFFFFFF);
		graphics.centeredText(this.font, statusLine(), this.width / 2, 19, 0xFFA0A0A0);
	}

	private static String statusLine() {
		LodRenderer r = FarView.renderer();
		LodWorld w = FarView.world();
		StringBuilder sb = new StringBuilder(DeviceProfile.get().toString());
		if (FarView.rendererFailed()) sb.append(" | renderer error, see log");
		if (r != null) {
			sb.append(String.format(" | %d nodes, %.0f MB", r.statDrawn, r.arena().used() / 1048576.0));
		}
		if (w != null) sb.append(" | generated ").append(w.generatedNodes.get());
		return sb.toString();
	}

	// ------------------------------------------------------------------------------------------------
	// Widgets
	// ------------------------------------------------------------------------------------------------

	private static final String[] HRES = {"1 block", "2 blocks", "4 blocks", "8 blocks", "16 blocks"};

	private static String hresLabel(int blocks) {
		return blocks + (blocks == 1 ? " block" : " blocks");
	}

	/**
	 * Button that cycles "Preset (current)" -> each value -> back. {@code stored} is the saved value ("" =
	 * follow the preset); enum values are saved by name, strings as-is.
	 */
	private <T> AbstractWidget choice(String name, T[] values, T effective, java.util.function.Function<T, String> label,
									  String stored, java.util.function.Consumer<String> set, String tip) {
		int idx = -1;
		for (int i = 0; i < values.length; i++) if (key(values[i]).equalsIgnoreCase(stored) || (!stored.isEmpty() && label.apply(values[i]).equalsIgnoreCase(stored))) idx = i;
		String text = idx < 0 ? "Preset (" + label.apply(effective) + ")" : label.apply(values[idx]);
		int cur = idx;
		Button b = Button.builder(Component.literal(name + ": " + text), btn -> {
			int next = cur + 1;
			set.accept(next >= values.length ? "" : key(values[next]));
			rebuildWidgets();
		}).tooltip(Tooltip.create(Component.literal(tip))).build();
		return b;
	}

	private static String key(Object v) {
		return v instanceof Enum<?> e ? e.name() : v.toString();
	}

	private interface BoolSetter {
		void set(boolean v);
	}

	private static AbstractWidget toggle(String name, boolean value, BoolSetter setter, String tip) {
		CycleButton<Boolean> b = CycleButton.onOffBuilder(value)
			.create(0, 0, 150, 20, Component.literal(name), (btn, v) -> setter.set(v));
		b.setTooltip(Tooltip.create(Component.literal(tip)));
		return b;
	}

	/**
	 * Integer slider. With {@code auto}, the leftmost position means -1 ("Auto": chosen per device).
	 */
	private static AbstractWidget slider(String name, int min, int max, int step, boolean auto, String unit,
										 IntSupplier get, IntConsumer set, String tip) {
		int steps = (max - min) / step + (auto ? 1 : 0);
		int cur = get.getAsInt();
		int pos = cur < 0 && auto ? 0 : (Math.clamp(cur, min, max) - min) / step + (auto ? 1 : 0);
		AbstractSliderButton s = new AbstractSliderButton(0, 0, 150, 20, Component.empty(), steps == 0 ? 0 : (double) pos / steps) {
			{
				updateMessage();
			}

			private int valueOf() {
				int p = (int) Math.round(this.value * steps);
				if (auto) {
					if (p == 0) return -1;
					p--;
				}
				return Math.min(max, min + p * step);
			}

			@Override
			protected void updateMessage() {
				int v = valueOf();
				String text = v < 0 ? "Auto" : v + (unit.isEmpty() ? "" : " " + unit);
				setMessage(Component.literal(name + ": " + text));
			}

			@Override
			protected void applyValue() {
				set.accept(valueOf());
			}
		};
		s.setTooltip(Tooltip.create(Component.literal(tip)));
		return s;
	}
}
