package dev.farview.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.farview.FarView;
import dev.farview.platform.DeviceProfile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.loader.api.FabricLoader;

/**
 * User settings, stored as config/farview.json. Values of -1 mean "pick automatically for this device".
 */
public final class FarViewConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	public boolean enabled = true;
	/** How far LODs reach, in chunks. */
	public int lodDistanceChunks = -1;
	/** Distance (blocks) out to which full 1-block detail is kept. Every level beyond doubles it. */
	public int detailDistance = -1;
	/** Generate LODs for terrain you have not visited yet (singleplayer only). */
	public boolean generator = true;
	/** Lower LOD detail automatically when the frame rate drops below the target. */
	public boolean adaptiveQuality = true;
	/** Frame rate the adaptive quality aims for. */
	public int targetFps = 120;
	/** Leave fences, bamboo, panes, ladders and other thin blocks out of LODs. */
	public boolean autoSeed = true;
	public boolean skipThinBlocks = true;
	/** Seeds for multiplayer servers (key = server address), set with /vantage seed. Lets LODs generate without a server. */
	public java.util.Map<String, Long> serverSeeds = new java.util.HashMap<>();
	/** Add simplified tree canopies to generated forests. */
	public boolean fakeTrees = true;
	/** Fill underground air pockets so caves don't cost triangles. */
	public boolean caveCulling = true;
	/** Worker threads for generation/meshing; -1 = auto. */
	public int workerThreads = -1;
	/** Max mesh upload per frame in KiB; -1 = auto. */
	public int uploadBudgetKb = -1;
	/** GPU memory cap for LOD geometry in MiB; -1 = auto. */
	public int maxGpuMemoryMb = -1;
	/** RAM cap for LOD data in MiB; -1 = auto (same as the GPU cap). Farthest data is dropped past it (it stays on disk). */
	public int maxRamMb = -1;
	/**
	 * Vertical quality (like Distant Horizons): HEIGHT_MAP, LOW, MEDIUM, HIGH, EXTREME or PIXEL_ART; empty =
	 * from the preset. How many separate layers (overhangs, caves, floating islands) each column keeps.
	 */
	public String verticalQuality = "";
	/**
	 * Detail drop-off (like Distant Horizons' horizontal quality): LOWEST, LOW, MEDIUM, HIGH or EXTREME;
	 * empty = from the preset. Higher keeps fine detail further away.
	 */
	public String dropoff = "";
	/**
	 * How closely unexplored terrain is sampled: FAST, BALANCED or FINE; empty = from the preset. FINE reads the
	 * world generator for every block near you, so generated LODs match real terrain much more closely.
	 */
	public String generationDetail = "";
	/** Finest horizontal LOD resolution in blocks: 1, 2, 4, 8 or 16; -1 = from the preset. */
	public int horizontalResolution = -1;
	/** LODs react to light: torches, lanterns, lava and other light sources glow, and the light they cast shows on far terrain. */
	public boolean lodLighting = true;
	/** Let LODs cast shadows in shader packs (Iris). */
	public boolean lodShadows = true;
	/** More LOD detail while zoomed in (Zoomify, OptiFine zoom, ...), like Distant Horizons. */
	public boolean zoomDetail = true;
	/** Distance fog over the far LODs (DH-style); off = no distance fog. The game's fog is always moved to the LOD edge. */
	public boolean lodFog = true;
	/** Show one extra predicted frame after each real one (26.3 only). */
	public boolean frameGeneration = false;
	/** Where LOD fog starts, in percent of the LOD distance. */
	public int fogStart = 80;
	/** Never draw or generate LODs beyond the world border. */
	public boolean limitToWorldBorder = true;
	/** Pause background work while frame times are above this many ms (0 = never). */
	public int throttleFrameMs = -1;
	/** Device preset: AUTO (detect), POTATO, LOW, MID or HIGH. Sets threads, memory, upload, throttle and quality. */
	public String devicePreset = "AUTO";
	/** With a shader pack: draw LOD water with the pack's water shader (waves, reflections); the sea floor under it is tinted by depth. */
	public boolean packWater = true; // renamed from shaderPackWater (default was off), so old configs get the new default

	public enum Device {
		AUTO("Auto"), POTATO("Potato"), LOW("Low-end"), MID("Mid-range"), HIGH("High-end");

		public final String label;

		Device(String label) { this.label = label; }

		public static Device parse(String s) {
			try { return valueOf(s); } catch (Exception e) { return AUTO; }
		}
	}

	/** Pick a device preset: it replaces the quality and performance overrides with the preset's values. */
	public void applyDevice(Device d) {
		devicePreset = d.name();
		applyQuality(GenDetail.LOWEST);
		generationDetail = "";
		workerThreads = -1;
		uploadBudgetKb = -1;
		maxGpuMemoryMb = -1;
		maxRamMb = -1;
		throttleFrameMs = -1;
	}
	/** Use GPU indirect multi-draw when the device supports it. */
	public boolean allowIndirectDraw = true;
	/** Procedural block texture strength in percent (0 = flat colours); -1 = from the preset. */
	public int lodTexture = -1;
	/** Shading strength in percent (advanced; the Ambient Occlusion setting overrides it); -1 = from LOD Quality. */
	public int shading = -1;
	/** Ambient occlusion (soft contact shadow where walls meet the ground): OFF, LOW or HIGH; empty = from LOD Quality. */
	public String ambientOcclusion = "";
	/** Draw LOD water see-through, so you can see the sea floor. */
	public boolean transparentWater = true;
	/** Water opacity in percent; -1 = auto (70). */
	public int waterOpacity = -1;

	// Resolved values (not saved).
	/** Top of the LOD distance setting, shown as "World Border": LODs then reach the border (they never pass it). */
	public static final int MAX_LOD_CHUNKS = 4096;
	public transient int rLodDistanceBlocks;
	public transient int rDetailDistance;
	public transient int rWorkers;
	public transient long rUploadBudget;
	public transient long rMaxGpuBytes;
	public transient long rMaxCpuBytes;
	public transient long rInitialGpuBytes;
	public transient VerticalQuality rVertical;
	public transient Dropoff rDropoff;
	/** Finest LOD level drawn: 2^level blocks per column. */
	public transient int rMinLevel;
	public transient int rThrottleMs;
	public transient GenDetail rGenDetail;
	/** Most LOD quads worth drawing per frame on this device; adaptive quality lowers detail above it. */
	public transient long rQuadBudget;
	public transient float rTextureStrength;
	public transient float rShading;
	public transient AO rAO;
	public transient float rWaterOpacity;
	public transient boolean rTransparentWater;

	/** Ambient occlusion strength. OFF costs nothing: the shader skips it. */
	public enum AO {
		OFF("Off", 0), LOW("Low", 50), HIGH("High", 100);

		public final String label;
		final int pct;

		AO(String label, int pct) { this.label = label; this.pct = pct; }

		public static AO parse(String s) {
			if (s != null) for (AO a : values()) if (a.name().equalsIgnoreCase(s.trim())) return a;
			return null;
		}

		public static AO nearest(float strength) {
			return strength < 0.25f ? OFF : (strength < 0.75f ? LOW : HIGH);
		}
	}

	/** Layers kept per column, like Distant Horizons' vertical quality. */
	public enum VerticalQuality {
		HEIGHT_MAP("Heightmap", 1), LOW("Low", 4), MEDIUM("Medium", 8), HIGH("High", 12), EXTREME("Extreme", 20),
		PIXEL_ART("Pixel art", 32);

		public final String label;
		public final int base;

		VerticalQuality(String label, int base) {
			this.label = label;
			this.base = base;
		}

		/** Layer cap for one LOD level: coarser levels keep fewer, except pixel art (and heightmap: always 1). */
		public int segments(int level) {
			if (this == HEIGHT_MAP) return 1;
			if (this == PIXEL_ART) return base;
			return Math.max(2, base - level * Math.max(1, base / 6));
		}

		public static VerticalQuality parse(String s, VerticalQuality def) {
			if (s != null) for (VerticalQuality v : values()) if (v.name().equalsIgnoreCase(s.trim())) return v;
			return def;
		}
	}

	/**
	 * LOD Quality: the one master scale, Lowest to 5090. Every step draws further, keeps finer blocks for longer, keeps more
	 * vertical layers, samples the world generator more closely and gets a bigger triangle budget.
	 */
	public enum GenDetail {
		//        label    chunks detail hres vertical                  dropoff           tex shade quadMul
		LOWEST("Lowest",     48,  112, 4, VerticalQuality.LOW,      Dropoff.LOWEST,    0,   0, 0.5),
		LOW("Low",           96,  224, 2, VerticalQuality.LOW,      Dropoff.LOW,      60,   0, 0.75),
		MEDIUM("Medium",    160,  384, 1, VerticalQuality.MEDIUM,   Dropoff.MEDIUM,  100,  50, 1.0),
		HIGH("High",        256,  640, 1, VerticalQuality.HIGH,     Dropoff.HIGH,    100, 100, 1.6),
		RTX_5090("5090",    512, 1280, 1, VerticalQuality.EXTREME,  Dropoff.EXTREME, 100, 100, 3.2);

		public final String label;
		final int chunks, detail, hres, texture, shading;
		final VerticalQuality vertical;
		final Dropoff dropoff;
		final double quadMul;

		GenDetail(String label, int chunks, int detail, int hres, VerticalQuality vertical, Dropoff dropoff, int texture, int shading, double quadMul) {
			this.label = label;
			this.chunks = chunks;
			this.detail = detail;
			this.hres = hres;
			this.vertical = vertical;
			this.dropoff = dropoff;
			this.texture = texture;
			this.shading = shading;
			this.quadMul = quadMul;
		}

		/** Sample spacing in columns for a LOD level (columns are 2^level blocks wide). */
		public int step(int level) {
			return switch (this) {
				case RTX_5090 -> level <= 2 ? 1 : (level <= 4 ? 2 : 4);
				case HIGH -> level <= 1 ? 1 : (level <= 3 ? 2 : 4);
				case MEDIUM -> level <= 1 ? 2 : 4;
				case LOW -> level <= 1 ? 4 : 8;
				case LOWEST -> 8;
			};
		}

		public static GenDetail parse(String s, GenDetail def) {
			if (s == null) return def;
			String t = s.trim();
			// Names from older versions.
			if (t.equalsIgnoreCase("FAST")) return MEDIUM;
			if (t.equalsIgnoreCase("BALANCED")) return HIGH;
			if (t.equalsIgnoreCase("FINE") || t.equals("5090")) return RTX_5090;
			for (GenDetail d : values()) if (d.name().equalsIgnoreCase(t)) return d;
			return def;
		}
	}

	/** How fast detail falls off with distance, like Distant Horizons' horizontal quality. */
	public enum Dropoff {
		LOWEST("Lowest", 1.5), LOW("Low", 1.75), MEDIUM("Medium", 2.0), HIGH("High", 2.4), EXTREME("Extreme", 2.9);

		public final String label;
		/** Each coarser level starts this many times further away than the previous one. */
		public final double growth;

		Dropoff(String label, double growth) {
			this.label = label;
			this.growth = growth;
		}

		public static Dropoff parse(String s, Dropoff def) {
			if (s != null) for (Dropoff d : values()) if (d.name().equalsIgnoreCase(s.trim())) return d;
			return def;
		}
	}

	/**
	 * Generator sample spacing for a level. The finest level the Max Horizontal Resolution allows (1 or 2 blocks) is
	 * always sampled column by column, so "1 block" really is 1-block terrain; coarser levels follow LOD Quality.
	 */
	public int genStep(int level) {
		return level == rMinLevel && level <= 1 ? 1 : rGenDetail.step(level);
	}

	/** True when a visual setting overrides the LOD Quality level. */
	public boolean customized() {
		return lodDistanceChunks > 0 || detailDistance > 0 || lodTexture >= 0 || shading >= 0
			|| !ambientOcclusion.isEmpty() || !verticalQuality.isEmpty() || !dropoff.isEmpty() || horizontalResolution > 0;
	}

	/** Pick a LOD Quality level: the individual visual settings go back to following it. */
	public void applyQuality(GenDetail g) {
		generationDetail = g.name();
		lodDistanceChunks = -1;
		detailDistance = -1;
		lodTexture = -1;
		shading = -1;
		ambientOcclusion = "";
		verticalQuality = "";
		dropoff = "";
		horizontalResolution = -1;
	}

	/** Water opacity actually used: the setting, or the vanilla water texture's own transparency. */
	public float waterAlpha() {
		return waterOpacity >= 0 ? rWaterOpacity : dev.farview.color.BlockColors.waterTextureAlpha;
	}

	public static Path path() {
		return FabricLoader.getInstance().getConfigDir().resolve("farview.json");
	}

	public static FarViewConfig load() {
		FarViewConfig cfg = null;
		Path p = path();
		try {
			if (Files.exists(p)) cfg = GSON.fromJson(Files.readString(p, StandardCharsets.UTF_8), FarViewConfig.class);
		} catch (Exception e) {
			FarView.LOG.warn("Could not read {}, using defaults", p, e);
		}
		if (cfg == null) cfg = new FarViewConfig();
		cfg.resolve(DeviceProfile.get());
		cfg.save();
		return cfg;
	}

	public void save() {
		try {
			Files.createDirectories(path().getParent());
			Files.writeString(path(), GSON.toJson(this), StandardCharsets.UTF_8);
		} catch (Exception e) {
			FarView.LOG.warn("Could not save config", e);
		}
	}

	/** Fill in automatic values from the device profile. */
	public void resolve(DeviceProfile dev) {
		int workers, uploadKb, maxMb, initMb, throttle, capChunks, capDetail;
		long quadBase;
		GenDetail def;
		switch (dev.kind) {
			case SNAPDRAGON_8_ELITE -> {
				// 2 prime Oryon cores + 6 performance cores. Keep the prime cores free for the render and
				// server threads; 3 workers at low priority keeps sustained clocks without thermal throttling.
				workers = 3; uploadKb = 2048; maxMb = 384; initMb = 128; throttle = 18;
				capChunks = 256; capDetail = 768; quadBase = 450_000L; def = GenDetail.MEDIUM;
			}
			case MOBILE_HIGH -> {
				workers = 3; uploadKb = 1024; maxMb = 256; initMb = 32; throttle = 26;
				capChunks = 160; capDetail = 384; quadBase = 350_000L; def = GenDetail.LOW;
			}
			case MOBILE -> {
				workers = 2; uploadKb = 512; maxMb = 128; initMb = 16; throttle = 30;
				capChunks = 96; capDetail = 224; quadBase = 220_000L; def = GenDetail.LOWEST;
			}
			default -> {
				workers = Math.max(2, Math.min(8, dev.cpuCores / 2)); uploadKb = 8192; maxMb = 1536; initMb = 96; throttle = 0;
				capChunks = 512; capDetail = 1536; quadBase = 2_500_000L; def = GenDetail.HIGH;
			}
		}
		switch (Device.parse(devicePreset)) {
			case POTATO -> {
				workers = 1; uploadKb = 256; maxMb = 96; initMb = 16; throttle = 30;
				capChunks = 64; capDetail = 128; quadBase = 120_000L; def = GenDetail.LOWEST;
			}
			case LOW -> {
				workers = 2; uploadKb = 512; maxMb = 160; initMb = 16; throttle = 24;
				capChunks = 128; capDetail = 256; quadBase = 220_000L; def = GenDetail.LOW;
			}
			case MID -> {
				workers = 2; uploadKb = 1024; maxMb = 320; initMb = 64; throttle = 18;
				capChunks = 256; capDetail = 512; quadBase = 450_000L; def = GenDetail.MEDIUM;
			}
			case HIGH -> {
				workers = Math.max(3, Math.min(8, dev.cpuCores / 2)); uploadKb = 4096; maxMb = 1024; initMb = 96; throttle = 12;
				capChunks = 512; capDetail = 1536; quadBase = 1_500_000L; def = GenDetail.HIGH;
			}
			default -> { }
		}
		GenDetail g = rGenDetail = GenDetail.parse(generationDetail, def);
		// Memory scales with the reach of the chosen level (area grows with distance, but coarser levels keep the
		// growth well below quadratic).
		int chunks = Math.min(g.chunks, capChunks);
		int detail = Math.min(g.detail, capDetail);
		maxMb = (int) (maxMb * Math.clamp((double) chunks / Math.max(1, Math.min(def.chunks, capChunks)), 0.4, 2.5));
		int texture = g.texture, shade = g.shading;
		VerticalQuality vq = g.vertical;
		Dropoff drop = g.dropoff;
		int hres = g.hres;
		rTextureStrength = Math.clamp(lodTexture >= 0 ? lodTexture : texture, 0, 200) / 100f;
		AO ao = AO.parse(ambientOcclusion);
		rShading = ao != null ? ao.pct / 100f : Math.clamp(shading >= 0 ? shading : shade, 0, 100) / 100f;
		rAO = AO.nearest(rShading);
		rWaterOpacity = Math.clamp(waterOpacity >= 0 ? waterOpacity : 73, 10, 100) / 100f;
		rTransparentWater = transparentWater && waterOpacity < 100;
		rVertical = VerticalQuality.parse(verticalQuality, vq);
		rDropoff = Dropoff.parse(dropoff, drop);
		int res = horizontalResolution > 0 ? horizontalResolution : hres;
		rMinLevel = Math.clamp(31 - Integer.numberOfLeadingZeros(Math.max(1, res)), 0, 4);
		rLodDistanceBlocks = Math.max(32, lodDistanceChunks > 0 ? lodDistanceChunks : chunks) * 16;
		rLodDistanceBlocks = Math.min(rLodDistanceBlocks, MAX_LOD_CHUNKS * 16);
		rDetailDistance = Math.max(64, detailDistance > 0 ? detailDistance : detail);
		rWorkers = Math.max(1, workerThreads > 0 ? workerThreads : workers);
		rUploadBudget = (long) Math.max(64, uploadBudgetKb > 0 ? uploadBudgetKb : uploadKb) * 1024L;
		rMaxGpuBytes = (long) Math.max(16, maxGpuMemoryMb > 0 ? maxGpuMemoryMb : maxMb) * 1024L * 1024L;
		rMaxCpuBytes = maxRamMb > 0 ? (long) Math.max(32, maxRamMb) * 1024L * 1024L : rMaxGpuBytes;
		// Never let LOD data take more than a quarter of the Java heap, whatever the setting says.
		rMaxCpuBytes = Math.min(rMaxCpuBytes, Runtime.getRuntime().maxMemory() / 4);
		rInitialGpuBytes = Math.min(rMaxGpuBytes, (long) initMb * 1024L * 1024L);
		rThrottleMs = throttleFrameMs >= 0 ? throttleFrameMs : throttle;
		rQuadBudget = (long) (quadBase * g.quadMul);
	}
}
