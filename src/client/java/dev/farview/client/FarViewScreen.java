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
 * FarView settings, laid out like Distant Horizons' menu: tabs on top, then a scrolling list with the option name
 * on the left and its control on the right, and the description of the hovered option at the bottom. Edits a
 * copy of the config; Done saves it and applies it immediately, Cancel discards it.
 */
public final class FarViewScreen extends Screen {
	private enum Tab {
		QUALITY("Quality"), APPEARANCE("Appearance"), GENERATION("Generation"), PERFORMANCE("Performance");

		final String label;

		Tab(String label) { this.label = label; }
	}

	private record Row(String label, AbstractWidget widget, String tip) {}

	private final @Nullable Screen parent;
	private final FarViewConfig cfg;
	private Tab tab = Tab.QUALITY;
	private boolean purgeArmed;
	private final List<Row> rows = new ArrayList<>();
	private double scroll;
	private int listTop, listBottom, rowH = 24, panelW;

	public FarViewScreen(@Nullable Screen parent) {
		super(Component.literal("FarView LOD Settings"));
		this.parent = parent;
		this.cfg = FarViewConfig.load();
	}

	@Override
	protected void init() {
		cfg.resolve(DeviceProfile.get()); // so "Preset (...)" labels show what the current preset picks
		rows.clear();
		int cx = this.width / 2;
		int top = 30;

		// Tab bar
		int tabW = Math.min(100, (this.width - 20) / Tab.values().length);
		Tab[] tabs = Tab.values();
		for (int i = 0; i < tabs.length; i++) {
			Tab t = tabs[i];
			Button b = Button.builder(Component.literal(t.label), btn -> {
				tab = t;
				scroll = 0;
				rebuildWidgets();
			}).bounds(cx - tabW * tabs.length / 2 + i * tabW, top, tabW - 2, 20).build();
			b.active = t != tab;
			addRenderableWidget(b);
		}

		switch (tab) {
			case QUALITY -> {
				FarViewConfig.Quality q = FarViewConfig.Quality.parse(cfg.quality);
				row("Quality Preset", Button.builder(Component.literal(q.label + (cfg.customized() ? " (custom)" : "")), b -> {
					FarViewConfig.Quality[] all = FarViewConfig.Quality.values();
					// Clicking a customized preset first resets it; after that it moves on to the next one.
					cfg.applyPreset(cfg.customized() ? q : all[(q.ordinal() + 1) % all.length]);
					rebuildWidgets();
				}).build(), "Low / Medium / High / Extreme, or Auto (tuned for this device). Sets everything below; changing "
					+ "one of those afterwards makes it Custom. Click again to reset.");
				row("Auto-Generate LODs", toggle(cfg.generator, v -> cfg.generator = v),
					"On: unexplored terrain is generated automatically as you move. Off: nothing is generated; you only see "
					+ "LODs that were already saved, and LODs still fill in from chunks you load. Turn off if constant "
					+ "generation hurts performance.");
				row("LODs Enabled", toggle(cfg.enabled, v -> cfg.enabled = v), "Master switch for all far terrain.");
				row("LOD Render Distance", slider(16, 1024, 16, true, " chunks",
					() -> cfg.lodDistanceChunks, v -> cfg.lodDistanceChunks = v),
					"How far LOD terrain reaches. Auto picks a value for this device.");
				row("LOD Quality", choice(FarViewConfig.GenDetail.values(), cfg.rGenDetail, v -> v.label, cfg.generationDetail,
					v -> cfg.generationDetail = v),
					"How accurately terrain you have not visited is generated. Fine reads the world generator for every "
						+ "block near you, so it matches real terrain; Fast is cheaper but blurrier. Raising it rebuilds "
						+ "generated LODs once.");
				row("Detail Distance", slider(4, 128, 2, true, " chunks",
					() -> cfg.detailDistance > 0 ? cfg.detailDistance / 16 : -1, v -> cfg.detailDistance = v < 0 ? -1 : v * 16),
					"LODs within this many chunks get the best detail allowed; past it, detail drops step by step (speed set "
						+ "by Horizontal Quality). With Adaptive Quality on, FPS is protected: detail is trimmed automatically "
						+ "if it costs too much.");
				row("Horizontal Quality", choice(FarViewConfig.Dropoff.values(), cfg.rDropoff, v -> v.label, cfg.dropoff,
					v -> cfg.dropoff = v),
					"How quickly LOD detail falls off with distance. Higher keeps fine detail further out, at a cost.");
				row("Max Horizontal Resolution", choice(HRES, hresLabel(1 << cfg.rMinLevel), v -> v,
					cfg.horizontalResolution > 0 ? hresLabel(cfg.horizontalResolution) : "",
					v -> cfg.horizontalResolution = v.isEmpty() ? -1 : Integer.parseInt(v.split(" ")[0])),
					"Finest LOD detail: one column per 1, 2, 4, 8 or 16 blocks. Larger is faster and uses less memory.");
				row("Vertical Quality", choice(FarViewConfig.VerticalQuality.values(), cfg.rVertical, v -> v.label,
					cfg.verticalQuality, v -> cfg.verticalQuality = v),
					"Layers kept per column (overhangs, caves, floating islands). Heightmap = only the surface, Pixel art = "
						+ "every layer at every distance.");
				row("Zoom Detail Boost", toggle(cfg.zoomDetail, v -> cfg.zoomDetail = v),
					"More LOD detail while you zoom in (Zoomify, OptiFine zoom...), like Distant Horizons.");
			}
			case APPEARANCE -> {
				row("Block Texture", slider(0, 100, 10, true, "%", () -> cfg.lodTexture, v -> cfg.lodTexture = v),
					"How strongly the real block textures show on LODs. 0 = flat colours.");
				row("Shading", slider(0, 100, 10, true, "%", () -> cfg.shading, v -> cfg.shading = v),
					"Soft shadow where walls meet the ground, on top of the per-side lighting.");
				row("Transparent Water", toggle(cfg.transparentWater, v -> cfg.transparentWater = v),
					"See the sea floor through LOD water, like real water.");
				row("Water Opacity", slider(10, 100, 5, true, "%", () -> cfg.waterOpacity, v -> cfg.waterOpacity = v),
					"How see-through LOD water is. Auto matches the real water texture (resource packs included).");
				row("LOD Shadows", toggle(cfg.lodShadows, v -> cfg.lodShadows = v),
					"Let LODs cast shadows in shader packs (needs Iris). Turn off if shadows cost too much FPS.");
				row("Extend Fog to LOD Edge", toggle(cfg.extendFog, v -> cfg.extendFog = v),
					"Moves the distance fog out to the end of the LODs.");
				row("Limit to World Border", toggle(cfg.limitToWorldBorder, v -> cfg.limitToWorldBorder = v),
					"LODs never extend past the world border.");
				row("Cave Culling", toggle(cfg.caveCulling, v -> cfg.caveCulling = v),
					"Fills underground air pockets so they cost no triangles.");
			}
			case GENERATION -> {
				row("Skip Thin Blocks", toggle(cfg.skipThinBlocks, v -> cfg.skipThinBlocks = v),
					"Leaves fences, bamboo, panes, ladders, doors, vines and similar blocks out of LODs; they only appear as real blocks up close.");
				row("Fake Trees", toggle(cfg.fakeTrees, v -> cfg.fakeTrees = v),
					"Adds simplified tree canopies to generated forests.");
				row("Delete Stored LODs", Button.builder(Component.literal(purgeArmed ? "Click again to confirm" : "Delete (this dimension)"), b -> {
					if (!purgeArmed) {
						purgeArmed = true;
					} else {
						purgeArmed = false;
						FarView.purge();
					}
					rebuildWidgets();
				}).build(), "Removes saved LOD data so it is rebuilt from scratch.");
			}
			case PERFORMANCE -> {
				row("Worker Threads", slider(1, Math.max(2, Runtime.getRuntime().availableProcessors()), 1, true, "",
					() -> cfg.workerThreads, v -> cfg.workerThreads = v),
					"Background threads for generation and meshing.");
				row("Upload Per Frame", slider(128, 16384, 128, true, " KB", () -> cfg.uploadBudgetKb, v -> cfg.uploadBudgetKb = v),
					"Max new LOD geometry sent to the GPU each frame. Lower = smoother, higher = faster loading.");
				row("GPU Memory Cap", slider(64, 4096, 64, true, " MB", () -> cfg.maxGpuMemoryMb, v -> cfg.maxGpuMemoryMb = v),
					"Most GPU memory LOD geometry may use.");
				row("Pause Work Above", slider(0, 60, 1, true, " ms", () -> cfg.throttleFrameMs, v -> cfg.throttleFrameMs = v),
					"Background work pauses while frames take longer than this. 0 = never pause.");
				row("Adaptive Quality", toggle(cfg.adaptiveQuality, v -> cfg.adaptiveQuality = v),
					"Lowers LOD detail on its own whenever the frame rate drops below the target, and raises it again when there is room.");
				row("Target FPS", slider(20, 240, 5, false, " fps", () -> cfg.targetFps, v -> cfg.targetFps = v),
					"Frame rate Adaptive Quality aims for.");
				row("GPU Multi-draw", toggle(cfg.allowIndirectDraw, v -> cfg.allowIndirectDraw = v),
					"Draws all LODs in a few GPU calls when supported. Turn off if a phone driver shows glitches.");
			}
		}

		// List geometry
		panelW = Math.min(360, this.width - 20);
		listTop = top + 26;
		listBottom = this.height - 56;
		rowH = Math.max(20, Math.min(24, (listBottom - listTop) / 6));
		int ctrlW = Math.min(170, panelW / 2 - 8);
		for (Row r : rows) {
			r.widget.setX(cx + panelW / 2 - ctrlW - 6);
			r.widget.setWidth(ctrlW);
			r.widget.setHeight(rowH - 4);
			addRenderableWidget(r.widget);
		}
		clampScroll();
		layoutRows();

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

	private void row(String label, AbstractWidget w, String tip) {
		rows.add(new Row(label, w, tip));
	}

	private void clampScroll() {
		double max = Math.max(0, rows.size() * rowH - (listBottom - listTop));
		scroll = Math.clamp(scroll, 0, max);
	}

	private void layoutRows() {
		for (int i = 0; i < rows.size(); i++) {
			AbstractWidget w = rows.get(i).widget;
			int y = listTop + i * rowH - (int) scroll + 2;
			w.setY(y);
			// Only rows fully inside the list are shown and clickable (no scissor needed).
			w.visible = y >= listTop && y + w.getHeight() <= listBottom;
		}
	}

	@Override
	public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
		if (y >= listTop && y <= listBottom) {
			scroll -= scrollY * rowH;
			clampScroll();
			layoutRows();
			return true;
		}
		return super.mouseScrolled(x, y, scrollX, scrollY);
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
		to.adaptiveQuality = from.adaptiveQuality;
		to.targetFps = from.targetFps;
		to.generator = from.generator;
		to.fakeTrees = from.fakeTrees;
		to.caveCulling = from.caveCulling;
		to.workerThreads = from.workerThreads;
		to.uploadBudgetKb = from.uploadBudgetKb;
		to.maxGpuMemoryMb = from.maxGpuMemoryMb;
		to.verticalQuality = from.verticalQuality;
		to.dropoff = from.dropoff;
		to.generationDetail = from.generationDetail;
		to.horizontalResolution = from.horizontalResolution;
		to.zoomDetail = from.zoomDetail;
		to.lodShadows = from.lodShadows;
		to.extendFog = from.extendFog;
		to.limitToWorldBorder = from.limitToWorldBorder;
		to.skipThinBlocks = from.skipThinBlocks;
		to.serverSeeds = from.serverSeeds;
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
		int cx = this.width / 2;
		// Dark panel behind the list, with a line under each row, like Distant Horizons.
		int x0 = cx - panelW / 2, x1 = cx + panelW / 2;
		graphics.fill(x0, listTop, x1, listBottom, 0xA0000000);
		for (int i = 0; i < rows.size(); i++) {
			int y = listTop + i * rowH - (int) scroll;
			if (y < listTop || y + rowH > listBottom) continue;
			graphics.fill(x0, y + rowH - 1, x1, y + rowH, 0x30FFFFFF);
		}
		super.extractRenderState(graphics, mouseX, mouseY, a);
		graphics.centeredText(this.font, "FarView LOD Settings", cx, 8, 0xFFFFFFFF);
		graphics.centeredText(this.font, statusLine(), cx, 19, 0xFFA0A0A0);
		String hover = null;
		for (int i = 0; i < rows.size(); i++) {
			Row r = rows.get(i);
			if (!r.widget.visible) continue;
			int y = listTop + i * rowH - (int) scroll;
			graphics.text(this.font, r.label, x0 + 8, y + (rowH - 8) / 2, 0xFFFFFFFF);
			if (mouseY >= y && mouseY < y + rowH && mouseX >= x0 && mouseX <= x1) hover = r.tip;
		}
		if (rows.size() * rowH > listBottom - listTop) {
			int barH = Math.max(12, (int) ((double) (listBottom - listTop) * (listBottom - listTop) / (rows.size() * rowH)));
			double max = rows.size() * rowH - (listBottom - listTop);
			int barY = listTop + (int) ((listBottom - listTop - barH) * (scroll / max));
			graphics.fill(x1 - 3, barY, x1 - 1, barY + barH, 0x90FFFFFF);
		}
		if (hover != null) {
			int ty = listBottom + 4;
			for (var line : this.font.split(Component.literal(hover), panelW)) {
				if (ty > this.height - 30) break;
				graphics.text(this.font, line, x0, ty, 0xFFC0C0C0);
				ty += 10;
			}
		}
	}

	// ------------------------------------------------------------------------------------------------
	// Widgets
	// ------------------------------------------------------------------------------------------------

	private interface BoolSetter {
		void set(boolean v);
	}

	private static final String[] HRES = {"1 block", "2 blocks", "4 blocks", "8 blocks", "16 blocks"};

	private static String hresLabel(int blocks) {
		return blocks + (blocks == 1 ? " block" : " blocks");
	}

	private static AbstractWidget toggle(boolean value, BoolSetter setter) {
		return CycleButton.onOffBuilder(value).displayOnlyValue()
			.create(0, 0, 150, 20, Component.empty(), (btn, v) -> setter.set(v));
	}

	/**
	 * Button that cycles "Preset (current)" -> each value -> back. {@code stored} is the saved value ("" =
	 * follow the preset); enum values are saved by name, strings as-is.
	 */
	private <T> AbstractWidget choice(T[] values, T effective, java.util.function.Function<T, String> label,
									  String stored, java.util.function.Consumer<String> set) {
		int idx = -1;
		for (int i = 0; i < values.length; i++) {
			if (key(values[i]).equalsIgnoreCase(stored) || (!stored.isEmpty() && label.apply(values[i]).equalsIgnoreCase(stored))) idx = i;
		}
		String text = idx < 0 ? "Preset (" + label.apply(effective) + ")" : label.apply(values[idx]);
		int cur = idx;
		return Button.builder(Component.literal(text), btn -> {
			int next = cur + 1;
			set.accept(next >= values.length ? "" : key(values[next]));
			rebuildWidgets();
		}).build();
	}

	private static String key(Object v) {
		return v instanceof Enum<?> e ? e.name() : v.toString();
	}

	/** Integer slider. With {@code auto}, the leftmost position means -1 ("Auto": chosen per device). */
	private static AbstractWidget slider(int min, int max, int step, boolean auto, String unit,
										 IntSupplier get, IntConsumer set) {
		int steps = (max - min) / step + (auto ? 1 : 0);
		int cur = get.getAsInt();
		int pos = cur < 0 && auto ? 0 : (Math.clamp(cur, min, max) - min) / step + (auto ? 1 : 0);
		return new AbstractSliderButton(0, 0, 150, 20, Component.empty(), steps == 0 ? 0 : (double) pos / steps) {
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
				setMessage(Component.literal(v < 0 ? "Auto" : v + unit));
			}

			@Override
			protected void applyValue() {
				set.accept(valueOf());
			}
		};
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
}
