package dev.farview.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.farview.FarView;
import dev.farview.platform.DeviceProfile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * User settings, stored as config/farview.json. Values of -1 mean "pick automatically for this device".
 */
public final class FarViewConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	public boolean enabled = true;
	/** Quality preset (like Distant Horizons): AUTO (tuned per device), LOW, MEDIUM, HIGH or EXTREME. */
	public String quality = "AUTO";
	/** How far LODs reach, in chunks. */
	public int lodDistanceChunks = -1;
	/** Distance (blocks) out to which full 1-block detail is kept. Every level beyond doubles it. */
	public int detailDistance = -1;
	/** Generate LODs for terrain you have not visited yet (singleplayer only). */
	public boolean generator = true;
	/** Lower LOD detail automatically when the frame rate drops below the target. */
	public boolean adaptiveQuality = true;
	/** Frame rate the adaptive quality aims for. */
	public int targetFps = 60;
	/** Leave fences, bamboo, panes, ladders and other thin blocks out of LODs. */
	public boolean autoSeed = true;
	public boolean skipThinBlocks = true;
	/** Seeds for multiplayer servers (key = server address), set with /farview seed. Lets LODs generate without a server. */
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
	/** Let LODs cast shadows in shader packs (Iris). */
	public boolean lodShadows = true;
	/** More LOD detail while zoomed in (Zoomify, OptiFine zoom, ...), like Distant Horizons. */
	public boolean zoomDetail = true;
	/** Extend fog to the LOD distance instead of the vanilla render distance. */
	public boolean extendFog = true;
	/** Never draw or generate LODs beyond the world border. */
	public boolean limitToWorldBorder = true;
	/** Pause background work while frame times are above this many ms (0 = never). */
	public int throttleFrameMs = -1;
	/** Use GPU indirect multi-draw when the device supports it. */
	public boolean allowIndirectDraw = true;
	/** Procedural block texture strength in percent (0 = flat colours); -1 = from the preset. */
	public int lodTexture = -1;
	/** Shading (soft occlusion at the foot of walls) strength in percent; -1 = from the preset. */
	public int shading = -1;
	/** Draw LOD water see-through, so you can see the sea floor. */
	public boolean transparentWater = true;
	/** Water opacity in percent; -1 = auto (70). */
	public int waterOpacity = -1;

	// Resolved values (not saved).
	public transient int rLodDistanceBlocks;
	public transient int rDetailDistance;
	public transient int rWorkers;
	public transient long rUploadBudget;
	public transient long rMaxGpuBytes;
	public transient long rInitialGpuBytes;
	public transient VerticalQuality rVertical;
	public transient Dropoff rDropoff;
	/** Finest LOD level drawn: 2^level blocks per column. */
	public transient int rMinLevel;
	public transient int rThrottleMs;
	public transient GenDetail rGenDetail;
	/** Most LOD quads worth drawing per frame on this device; adaptive quality lowers detail above it. */
	public transient long rQuadBudget;
	public transient Quality rQuality;
	public transient float rTextureStrength;
	public transient float rShading;
	public transient float rWaterOpacity;
	public transient boolean rTransparentWater;

	/** Visual presets. AUTO uses the device profile. */
	public enum Quality {
		AUTO("Auto (device)", 0, 0, null, null, 1, -1, -1, 2),
		LOW("Low", 64, 112, VerticalQuality.LOW, Dropoff.LOW, 2, 0, 0, 1),
		MEDIUM("Medium", 128, 256, VerticalQuality.MEDIUM, Dropoff.HIGH, 1, 100, 80, 3),
		HIGH("High", 256, 416, VerticalQuality.HIGH, Dropoff.HIGH, 1, 100, 100, 3),
		EXTREME("Extreme", 512, 640, VerticalQuality.EXTREME, Dropoff.EXTREME, 1, 100, 100, 4);

		public final String label;
		final int chunks, detail, hres, texture, shading, gen;
		final VerticalQuality vertical;
		final Dropoff dropoff;

		Quality(String label, int chunks, int detail, VerticalQuality vertical, Dropoff dropoff, int hres, int texture, int shading, int gen) {
			this.gen = gen;
			this.label = label;
			this.chunks = chunks;
			this.detail = detail;
			this.vertical = vertical;
			this.dropoff = dropoff;
			this.hres = hres;
			this.texture = texture;
			this.shading = shading;
		}

		public static Quality parse(String s) {
			if (s != null) {
				for (Quality q : values()) if (q.name().equalsIgnoreCase(s.trim())) return q;
			}
			return AUTO;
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

	/** How closely generated (unexplored) terrain is sampled, from Lowest to 5090. */
	public enum GenDetail {
		LOWEST("Lowest"), LOW("Low"), MEDIUM("Medium"), HIGH("High"), RTX_5090("5090");

		public final String label;

		GenDetail(String label) { this.label = label; }

		/** Sample spacing in columns for a LOD level (columns are 2^level blocks wide). */
		public int step(int level) {
			return switch (this) {
				case RTX_5090 -> level <= 1 ? 1 : (level <= 3 ? 2 : 4);
				case HIGH -> level <= 3 ? 2 : 4;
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

	/** True when a visual setting overrides the preset. */
	public boolean customized() {
		return lodDistanceChunks > 0 || detailDistance > 0 || lodTexture >= 0 || shading >= 0
			|| !generationDetail.isEmpty() || !verticalQuality.isEmpty() || !dropoff.isEmpty() || horizontalResolution > 0;
	}

	/** Select a preset: visual settings go back to following it. */
	public void applyPreset(Quality q) {
		quality = q.name();
		lodDistanceChunks = -1;
		detailDistance = -1;
		lodTexture = -1;
		shading = -1;
		verticalQuality = "";
		dropoff = "";
		generationDetail = "";
		horizontalResolution = -1;
	}

	/** Water opacity actually used: the setting, or the vanilla water texture's own transparency. */
	public float waterAlpha() {
		return waterOpacity >= 0 ? rWaterOpacity : dev.farview.color.BlockColors.waterTextureAlpha;
	}

	public static Path path() {
		return net.minecraft.client.Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("farview.json");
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
		int chunks, detail, workers, uploadKb, maxMb, initMb, segs, throttle, step;
		switch (dev.kind) {
			case SNAPDRAGON_8_ELITE -> {
				// 2 prime Oryon cores + 6 performance cores. Keep the prime cores free for the render and
				// server threads; 3 workers at low priority keeps sustained clocks without thermal throttling.
				chunks = 128; detail = 288; workers = 3; uploadKb = 2048; maxMb = 384; initMb = 128; segs = 10; throttle = 24; step = 2;
			}
			case MOBILE_HIGH -> {
				chunks = 96; detail = 128; workers = 3; uploadKb = 1024; maxMb = 256; initMb = 32; segs = 8; throttle = 26; step = 1;
			}
			case MOBILE -> {
				chunks = 64; detail = 96; workers = 2; uploadKb = 512; maxMb = 128; initMb = 16; segs = 6; throttle = 30; step = 0;
			}
			default -> {
				chunks = 256; detail = 416; workers = Math.max(2, Math.min(8, dev.cpuCores / 2)); uploadKb = 8192; maxMb = 1536; initMb = 96; segs = 16; throttle = 0; step = 2;
			}
		}
		Quality q = rQuality = Quality.parse(quality);
		int texture = 100, shade = 100;
		VerticalQuality vq = segs >= 16 ? VerticalQuality.HIGH : VerticalQuality.MEDIUM;
		Dropoff drop = Dropoff.MEDIUM;
		int hres = 1;
		int gen = step + 1;
		if (q != Quality.AUTO) {
			gen = q.gen;
			// Scale the memory cap with the reach the preset asks for (area grows with distance, but coarser
			// levels keep the growth well below quadratic).
			double scale = net.minecraft.util.Mth.clamp((double) q.chunks / chunks, 0.5, 2.5);
			maxMb = (int) (maxMb * scale);
			chunks = q.chunks;
			detail = q.detail;
			vq = q.vertical;
			drop = q.dropoff;
			hres = q.hres;
			texture = q.texture;
			shade = q.shading;
		}
		rTextureStrength = net.minecraft.util.Mth.clamp(lodTexture >= 0 ? lodTexture : texture, 0, 200) / 100f;
		rShading = net.minecraft.util.Mth.clamp(shading >= 0 ? shading : shade, 0, 100) / 100f;
		rWaterOpacity = net.minecraft.util.Mth.clamp(waterOpacity >= 0 ? waterOpacity : 73, 10, 100) / 100f;
		rTransparentWater = transparentWater && waterOpacity < 100;
		rVertical = VerticalQuality.parse(verticalQuality, vq);
		rDropoff = Dropoff.parse(dropoff, drop);
		int res = horizontalResolution > 0 ? horizontalResolution : hres;
		rMinLevel = net.minecraft.util.Mth.clamp(31 - Integer.numberOfLeadingZeros(Math.max(1, res)), 0, 4);
		rLodDistanceBlocks = Math.max(32, lodDistanceChunks > 0 ? lodDistanceChunks : chunks) * 16;
		rLodDistanceBlocks = Math.min(rLodDistanceBlocks, 16384);
		rDetailDistance = Math.max(64, detailDistance > 0 ? detailDistance : detail);
		rWorkers = Math.max(1, workerThreads > 0 ? workerThreads : workers);
		rUploadBudget = (long) Math.max(64, uploadBudgetKb > 0 ? uploadBudgetKb : uploadKb) * 1024L;
		rMaxGpuBytes = (long) Math.max(16, maxGpuMemoryMb > 0 ? maxGpuMemoryMb : maxMb) * 1024L * 1024L;
		rInitialGpuBytes = Math.min(rMaxGpuBytes, (long) initMb * 1024L * 1024L);
		rThrottleMs = throttleFrameMs >= 0 ? throttleFrameMs : throttle;
		rQuadBudget = switch (dev.kind) {
			case SNAPDRAGON_8_ELITE -> 450_000L;
			case MOBILE_HIGH -> 350_000L;
			case MOBILE -> 220_000L;
			default -> 4_000_000L;
		};
		rGenDetail = GenDetail.parse(generationDetail, GenDetail.values()[net.minecraft.util.Mth.clamp(gen, 0, 4)]);
	}
}
