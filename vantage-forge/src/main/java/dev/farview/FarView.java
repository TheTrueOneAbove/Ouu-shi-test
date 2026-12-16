package dev.farview;

import dev.farview.config.FarViewConfig;
import dev.farview.core.LodWorld;
import dev.farview.gen.FastGenerator;
import dev.farview.ingest.ChunkSnapshot;
import dev.farview.platform.DeviceProfile;
import dev.farview.render.LodRenderer;
import dev.farview.storage.LodStorage;
import dev.farview.v.GpuBackend;
import dev.farview.work.Workers;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.world.level.chunk.LevelChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Global entry point tying config, workers, the per-dimension LOD world and the renderer together. */
public final class FarView {
	public static final String MOD_ID = "farview";
	public static final Logger LOG = LoggerFactory.getLogger("FarView");

	private static volatile FarViewConfig config;
	private static Workers workers;
	private static LodWorld world;
	private static ClientLevel worldLevel;
	private static LodRenderer renderer;
	private static boolean rendererFailed;
	private static volatile float frameTimeMs = 16f;
	private static long lastFrameNanos;

	private FarView() {}

	public static void init() {
		config = FarViewConfig.load();
		// Resolve now from the CPU-side profile; refined once the GPU is known (first rendered frame).
		config.resolve(DeviceProfile.get());
		dev.farview.color.BlockColors.skipThin = config.skipThinBlocks;
		dev.farview.color.BlockColors.glowEmitters = config.lodLighting;
		dev.farview.ingest.ChunkSnapshot.captureLight = config.lodLighting;
		LOG.info("FarView starting on {}", DeviceProfile.get());
	}

	public static FarViewConfig config() { return config; }
	public static LodWorld world() { return world; }
	public static LodRenderer renderer() { return renderer; }
	public static Workers workers() { return workers; }
	public static float frameTimeMs() { return frameTimeMs; }
	public static boolean rendererFailed() { return rendererFailed; }

	public static boolean active() {
		return config != null && config.enabled && world != null;
	}

	private static volatile org.joml.Matrix4f viewMatrix;
	public static org.joml.Matrix4f viewMatrix() { return viewMatrix; }
	public static void setViewMatrix(org.joml.Matrix4f m) { viewMatrix = m; }
	private static volatile float fovDegrees = 70f;
	public static float fov() { return fovDegrees; }
	public static void setFov(float f) { fovDegrees = f; }

	/** Far clip distance needed to see the LODs (0 when inactive). */
	public static float farPlaneBlocks() {
		return active() ? config.rLodDistanceBlocks * 1.5f + 512f : 0f;
	}

	/** Where fog should end (0 = leave vanilla fog alone). */
	public static float fogEndBlocks() {
		return active() ? config.rLodDistanceBlocks : 0f;
	}

	/** Distance fog start and end for LODs, in blocks: from {@code fogStart}% to the LOD edge, or past everything when LOD Fog is off. */
	public static float fogStartBlocks() {
		return config.lodFog ? fogEndBlocks() * Math.max(0, Math.min(99, config.fogStart)) / 100f : 1.0e9f;
	}

	public static float fogFarBlocks() {
		return config.lodFog ? fogEndBlocks() : 2.0e9f;
	}

	// ------------------------------------------------------------------------------------------------
	// Render hooks (called from version mixins)
	// ------------------------------------------------------------------------------------------------

	public static void beforeLevelRender() {
		long now = System.nanoTime();
		if (lastFrameNanos != 0) {
			float dt = (now - lastFrameNanos) / 1_000_000f;
			frameTimeMs = frameTimeMs * 0.9f + Math.min(dt, 250f) * 0.1f;
		}
		lastFrameNanos = now;
		if (rendererFailed) return;
		try {
			if (renderer == null) {
				GpuBackend backend = new GpuBackend();
				DeviceProfile prof = DeviceProfile.refineWithGpu(backend.deviceName());
				config.resolve(prof);
				LOG.info("FarView renderer on {} ({}) - device profile: {}, indirect draws: {}",
					backend.deviceName(), backend.backendName(), prof, backend.supportsIndirect() && config.allowIndirectDraw);
				renderer = new LodRenderer(backend);
			}
			renderer.prepare();
		} catch (Throwable t) {
			rendererFailed = true;
			LOG.error("FarView renderer failed and has been disabled for this session", t);
		}
	}

	/** Draws everything and says whether anything was drawn (so the caller knows to clear depth). */
	public static boolean drawInPassGl() {
		if (renderer == null || rendererFailed) return false;
		try {
			return renderer.drawAll();
		} catch (Throwable t) {
			rendererFailed = true;
			LOG.error("FarView draw failed and has been disabled for this session", t);
			return false;
		}
	}

	public static void drawInPass(Object pass) {
		if (renderer == null || rendererFailed) return;
		try {
			renderer.draw(pass);
		} catch (Throwable t) {
			rendererFailed = true;
			LOG.error("FarView draw failed and has been disabled for this session", t);
		}
	}

	public static void drawShadow(org.joml.Matrix4f modelView, org.joml.Matrix4f projection, double cx, double cy, double cz) {
		if (renderer == null || rendererFailed) return;
		try {
			renderer.drawShadow(modelView, projection, cx, cy, cz);
		} catch (Throwable t) {
			rendererFailed = true;
			LOG.error("FarView shadow draw failed and has been disabled for this session", t);
		}
	}

	public static void drawWaterInPass(Object pass) {
		if (renderer == null || rendererFailed) return;
		try {
			renderer.drawWater(pass);
		} catch (Throwable t) {
			rendererFailed = true;
			LOG.error("FarView water draw failed and has been disabled for this session", t);
		}
	}

	// ------------------------------------------------------------------------------------------------
	// World lifecycle
	// ------------------------------------------------------------------------------------------------

	public static void tick() {
		Minecraft mc = Minecraft.getInstance();
		ClientLevel level = mc.level;
		if (level != worldLevel) {
			closeWorld();
			seedAsked = false;
			seedTicks = 0;
			if (level != null && config.enabled) openWorld(mc, level);
		}
		// On servers there is no world generator to ask. If the seed is unknown, ask the server once with /seed
		// (works wherever the player may run it) and remember the answer, so LODs fill in on their own.
		if (level != null && config.enabled && config.autoSeed && !genActive && !seedAsked
			&& mc.getSingleplayerServer() == null && mc.getConnection() != null && ++seedTicks > 80) {
			seedAsked = true;
			awaitingSeed = true;
			mc.getConnection().sendCommand("seed");
		}
	}

	private static boolean seedAsked, awaitingSeed, genActive;
	private static int seedTicks;
	private static final java.util.regex.Pattern SEED = java.util.regex.Pattern.compile("(-?\\d{1,20})");

	/** Watches chat for the answer to our own /seed request. Returns true if the message was ours and should be hidden. */
	public static boolean onGameMessage(net.minecraft.network.chat.Component msg) {
		if (!awaitingSeed) return false;
		if (!(msg.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents tc)) return false;
		String key = tc.getKey();
		if (key.equals("commands.seed.success")) {
			awaitingSeed = false;
			java.util.regex.Matcher m = SEED.matcher(msg.getString());
			if (m.find()) {
				try {
					Minecraft mc = Minecraft.getInstance();
					config.serverSeeds.put(worldId(mc), Long.parseLong(m.group(1)));
					config.save();
					LOG.info("Vantage: learned the server seed, generating LODs from it");
					closeWorld();
					if (mc.level != null) openWorld(mc, mc.level);
				} catch (Throwable t) {
					LOG.warn("Could not use the server seed", t);
				}
			}
			return true;
		}
		if (key.startsWith("commands.") || key.startsWith("command.") || key.equals("commands.help.failed")
			|| key.equals("command.unknown.command") || key.equals("command.context.here")) {
			// Not allowed to run /seed here: stop waiting; LODs come from the chunks you load.
			awaitingSeed = false;
		}
		return false;
	}

	private static void openWorld(Minecraft mc, ClientLevel level) {
		if (workers == null) workers = new Workers(config.rWorkers);
		String dim = level.dimension().location().toString().replace(':', '_').replace('/', '_');
		Path root = mc.gameDirectory.toPath().resolve("farview").resolve(worldId(mc)).resolve(dim);
		FastGenerator gen = null;
		try {
			gen = FastGenerator.create(mc.getSingleplayerServer(), level.dimension());
			if (gen == null && mc.getSingleplayerServer() == null) {
				// Multiplayer: no world generator to ask, but with the server's seed the vanilla terrain can be computed.
				Long seed = config.serverSeeds.get(worldId(mc));
				if (seed != null) gen = FastGenerator.fromSeed(seed, level.dimension(), level.getMinBuildHeight(), level.getHeight());
			}
		} catch (Throwable t) {
			LOG.warn("LOD generator unavailable for {}", dim, t);
		}
		LodStorage storage = new LodStorage(root);
		checkPalette(storage);
		world = new LodWorld(dim, level.getMinBuildHeight(), storage, gen, workers);
		worldLevel = level;
		genActive = gen != null;
		LOG.info("Vantage: opened {} (generator: {})", root, gen != null ? "fast" : "off");
	}

	/**
	 * Stored LODs refer to blocks by registry id (for their textures). If the block list changed (mods added
	 * or removed, game update), those ids no longer match: start over rather than show wrong textures.
	 */
	private static void checkPalette(LodStorage storage) {
		try {
			String want = Long.toHexString(dev.farview.color.BlockColors.paletteHash());
			Path f = storage.root().resolve("palette.txt");
			String have = java.nio.file.Files.exists(f) ? java.nio.file.Files.readString(f).trim() : null;
			if (have != null && !have.equals(want)) {
				LOG.info("FarView: block list changed since these LODs were saved; rebuilding them");
				storage.purge();
			}
			java.nio.file.Files.createDirectories(storage.root());
			java.nio.file.Files.writeString(f, want);
		} catch (Exception e) {
			LOG.warn("FarView: could not check the block palette", e);
		}
	}

	public static void closeWorld() {
		if (world != null) {
			LodWorld w = world;
			world = null;
			if (workers != null) workers.clear();
			w.close();
			if (renderer != null) renderer.reset();
		}
		worldLevel = null;
	}

	private static String worldId(Minecraft mc) {
		String id;
		if (mc.getSingleplayerServer() != null) {
			// Name and seed: worlds share default names ("New World"), and one world's LODs must never show in another.
			id = "sp_" + mc.getSingleplayerServer().getWorldData().getLevelName() + "_" + Long.toHexString(mc.getSingleplayerServer().overworld().getSeed());
		} else {
			ServerData sd = mc.getCurrentServer();
			id = "mp_" + (sd != null ? sd.ip : "unknown");
		}
		return id.replaceAll("[^A-Za-z0-9._-]", "_");
	}

	public static void onChunkLoad(ClientLevel level, LevelChunk chunk) {
		LodWorld w = world;
		if (w == null || level != worldLevel) return;
		ChunkSnapshot s = ChunkSnapshot.of(chunk);
		if (s != null) w.ingest(s);
	}

	public static void onColorsRebuilt() {
		LodWorld w = world;
		if (w != null) w.remeshAll();
	}

	public static String currentWorldId() {
		return worldId(Minecraft.getInstance());
	}

	public static void reloadConfig() {
		FarViewConfig fresh = FarViewConfig.load();
		dev.farview.ingest.ChunkSnapshot.captureLight = fresh.lodLighting;
		if (dev.farview.color.BlockColors.glowEmitters != fresh.lodLighting) {
			dev.farview.color.BlockColors.glowEmitters = fresh.lodLighting;
			dev.farview.color.BlockColors.invalidate();
		}
		if (dev.farview.color.BlockColors.skipThin != fresh.skipThinBlocks) {
			dev.farview.color.BlockColors.skipThin = fresh.skipThinBlocks;
			dev.farview.color.BlockColors.invalidate();
		}
		fresh.resolve(DeviceProfile.get());
		FarViewConfig old = config;
		config = fresh;
		// Give the renderer another chance after a settings change.
		rendererFailed = false;
		Minecraft mc = Minecraft.getInstance();
		// Most settings apply live: only reopen when the world or the thread count must change (each reopen
		// rebuilds every LOD in memory and on the GPU).
		if (world != null && mc.level == worldLevel && config.enabled && old.rWorkers == config.rWorkers
			&& old.rMaxGpuBytes == config.rMaxGpuBytes) {
			world.remeshAll();
			return;
		}
		closeWorld();
		if (workers != null) {
			workers.shutdown();
			workers = null;
		}
		if (mc.level != null && config.enabled) openWorld(mc, mc.level);
	}

	/** Delete all stored LODs for the current dimension and rebuild them. */
	public static void purge() {
		LodWorld w = world;
		if (w == null) return;
		if (workers != null) workers.clear();
		w.purge();
		if (renderer != null) renderer.reset();
	}

	public static void onChunkUnload(ClientLevel level, LevelChunk chunk) {
		// Re-capture on unload so block edits made while the chunk was loaded end up in the LODs.
		onChunkLoad(level, chunk);
	}

	public static void shutdown() {
		closeWorld();
		if (workers != null) workers.shutdown();
		if (renderer != null) renderer.close();
	}
}
