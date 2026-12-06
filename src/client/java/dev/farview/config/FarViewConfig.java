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
	/** Base segment cap per column at level 0. */
	public int maxSegments = -1;
	/** Extend fog to the LOD distance instead of the vanilla render distance. */
	public boolean extendFog = true;
	/** Pause background work while frame times are above this many ms (0 = never). */
	public int throttleFrameMs = -1;
	/** Use GPU indirect multi-draw when the device supports it. */
	public boolean allowIndirectDraw = true;

	// Resolved values (not saved).
	public transient int rLodDistanceBlocks;
	public transient int rDetailDistance;
	public transient int rWorkers;
	public transient long rUploadBudget;
	public transient long rMaxGpuBytes;
	public transient long rInitialGpuBytes;
	public transient int rMaxSegments;
	public transient int rThrottleMs;
	public transient int rGenSamplesStep;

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
		int chunks, detail, workers, uploadKb, maxMb, initMb, segs, throttle, step;
		switch (dev.kind) {
			case SNAPDRAGON_8_ELITE -> {
				// 2 prime Oryon cores + 6 performance cores. Keep the prime cores free for the render and
				// server threads; 3 workers at low priority keeps sustained clocks without thermal throttling.
				chunks = 128; detail = 160; workers = 3; uploadKb = 1536; maxMb = 384; initMb = 48; segs = 10; throttle = 24; step = 4;
			}
			case MOBILE_HIGH -> {
				chunks = 96; detail = 128; workers = 3; uploadKb = 1024; maxMb = 256; initMb = 32; segs = 8; throttle = 26; step = 4;
			}
			case MOBILE -> {
				chunks = 64; detail = 96; workers = 2; uploadKb = 512; maxMb = 128; initMb = 16; segs = 6; throttle = 30; step = 4;
			}
			default -> {
				chunks = 256; detail = 256; workers = Math.max(2, Math.min(8, dev.cpuCores / 2)); uploadKb = 8192; maxMb = 1536; initMb = 96; segs = 16; throttle = 0; step = 2;
			}
		}
		rLodDistanceBlocks = Math.max(32, lodDistanceChunks > 0 ? lodDistanceChunks : chunks) * 16;
		rLodDistanceBlocks = Math.min(rLodDistanceBlocks, 16384);
		rDetailDistance = Math.max(64, detailDistance > 0 ? detailDistance : detail);
		rWorkers = Math.max(1, workerThreads > 0 ? workerThreads : workers);
		rUploadBudget = (long) Math.max(64, uploadBudgetKb > 0 ? uploadBudgetKb : uploadKb) * 1024L;
		rMaxGpuBytes = (long) Math.max(16, maxGpuMemoryMb > 0 ? maxGpuMemoryMb : maxMb) * 1024L * 1024L;
		rInitialGpuBytes = Math.min(rMaxGpuBytes, (long) initMb * 1024L * 1024L);
		rMaxSegments = Math.max(2, Math.min(32, maxSegments > 0 ? maxSegments : segs));
		rThrottleMs = throttleFrameMs >= 0 ? throttleFrameMs : throttle;
		rGenSamplesStep = step;
	}
}
