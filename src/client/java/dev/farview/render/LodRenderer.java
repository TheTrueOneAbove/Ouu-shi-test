package dev.farview.render;

import dev.farview.FarView;
import dev.farview.color.BlockColors;
import dev.farview.config.FarViewConfig;
import dev.farview.core.LodNode;
import dev.farview.core.LodWorld;
import dev.farview.core.NodeKey;
import dev.farview.mesh.LodMesher;
import dev.farview.mesh.Mesh;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

/**
 * Render-thread side: chooses which nodes to draw (quadtree LOD selection), uploads finished meshes within a
 * per-frame budget, culls, and builds the draw commands that the backend issues inside the main pass.
 */
public final class LodRenderer {
	private final RenderBackend backend;
	private final Arena arena = new Arena();
	private final Set<LodNode> onGpu = new HashSet<>();
	private final List<LodNode> uploadQueue = new ArrayList<>();

	private final List<LodNode> draw = new ArrayList<>();
	private final List<Boolean> drawClip = new ArrayList<>();
	private final FrustumIntersection frustum = new FrustumIntersection();
	private final Matrix4f viewRot = new Matrix4f();
	private final Matrix4f cullProj = new Matrix4f();

	private static final ByteBuffer ZEROS = MemoryUtil.memCalloc(Arena.ALIGN);
	private ByteBuffer uniforms = MemoryUtil.memAlloc(RenderBackend.UNIFORM_SLOT * 8);
	private ByteBuffer commands = MemoryUtil.memAlloc(RenderBackend.COMMAND_BYTES * 4096);
	/** Reused upload buffer for mesh data plus alignment padding (no allocation per upload). */
	private ByteBuffer padBuf = MemoryUtil.memAlloc(256 * 1024);
	private int[] cmdArray = new int[4 * 4096];
	private final RenderBackend.Batch[] batches = new RenderBackend.Batch[8];
	private int batchCount;

	private int originX = Integer.MIN_VALUE, originZ, originId, prevOriginId = -1;
	private int prevOriginX, prevOriginZ;
	private long frame;
	private double camX, camY, camZ;
	private int clipRadius;
	private boolean active;

	// Stats
	public int statDrawn, statCulled, statCommands, statUploadsKb;
	/** Drawn nodes per LOD level and the distance of the nearest one: shows where coarse detail starts. */
	public final int[] statLevelNodes = new int[NodeKey.MAX_LEVEL + 1];
	public final double[] statLevelNear = new double[NodeKey.MAX_LEVEL + 1];
	public long statQuads;

	public LodRenderer(RenderBackend backend) {
		this.backend = backend;
		for (int i = 0; i < batches.length; i++) batches[i] = new RenderBackend.Batch();
	}

	public RenderBackend backend() { return backend; }
	public Arena arena() { return arena; }

	/** Called at the start of level rendering, before the main render pass opens. */
	public void prepare() {
		active = false;
		batchCount = 0;
		FarViewConfig cfg = FarView.config();
		LodWorld world = FarView.world();
		Minecraft mc = Minecraft.getInstance();
		ClientLevel level = mc.level;
		freeEvicted(world);
		logMemory(world);
		boolean formatChanged = backend.beginFrame();
		dev.farview.mesh.LodMesher.tiled = backend.perNodeDraws();
		if (formatChanged) rebuildGpu(world);
		quadBytes = backend.quadBytes();
		if (!cfg.enabled || world == null || level == null) return;
		long t0 = System.nanoTime();
		BlockColors.ensureBuilt();
		int[] table = BlockColors.spriteTable;
		if (table != null && spriteTableVersion != BlockColors.spriteTableVersion) {
			spriteTableVersion = BlockColors.spriteTableVersion;
			backend.uploadSpriteTable(table, BlockColors.SPRITE_TABLE_W, BlockColors.SPRITE_TABLE_H);
		}

		Camera camera = mc.gameRenderer.mainCamera();
		if (!camera.isInitialized()) return;
		frame++;
		Vec3 pos = camera.position();
		camX = pos.x;
		camY = pos.y;
		camZ = pos.z;
		world.setCamera(camX, camZ);

		updateOrigin(world);

		int lodRadius = cfg.rLodDistanceBlocks;
		borderOn = false;
		if (cfg.limitToWorldBorder) {
			var wb = level.getWorldBorder();
			if (wb.getSize() < 5.0E7) {
				borderOn = true;
				bMinX = wb.getMinX(); bMaxX = wb.getMaxX(); bMinZ = wb.getMinZ(); bMaxZ = wb.getMaxZ();
				// Nothing past the border is drawn: its farthest corner bounds the radius (the "World Border" distance).
				double fx = Math.max(Math.abs(camX - bMinX), Math.abs(camX - bMaxX)), fz = Math.max(Math.abs(camZ - bMinZ), Math.abs(camZ - bMaxZ));
				lodRadius = (int) Math.min(lodRadius, Math.ceil(Math.hypot(fx, fz)));
			}
		}
		// Zooming in (Zoomify, OptiFine zoom, ...) narrows the FOV: terrain gets that much bigger on screen, so
		// it needs that much more detail, like Distant Horizons does. Distances are scaled, not the settings.
		double baseFov = Math.max(30, mc.options.fov().get());
		zoom = Math.clamp(Math.tan(Math.toRadians(camera.getFov()) / 2) / Math.tan(Math.toRadians(baseFov) / 2), 0.03, 1.0);
		if (zoom > 0.97 || !cfg.zoomDetail) zoom = 1.0;
		fwdX = camera.forwardVector().x();
		fwdZ = camera.forwardVector().z();
		double fl = Math.hypot(fwdX, fwdZ);
		fwdX = fl < 1e-4 ? 0 : fwdX / fl;
		fwdZ = fl < 1e-4 ? 0 : fwdZ / fl;
		double aspect = (double) mc.getWindow().getWidth() / Math.max(1, mc.getWindow().getHeight());
		halfView = Math.atan(Math.tan(Math.toRadians(camera.getFov()) / 2) * aspect) + 0.35;
		govern(cfg);
		// Voxy-style: detail follows on-screen size. A taller screen (in pixels per radian) shows each block bigger,
		// so it gets proportionally more detail; never less than configured, so small phone screens keep near detail.
		double px = mc.getWindow().getHeight() / (2 * Math.tan(Math.toRadians(baseFov) / 2)); // zoom is in zoomBoost
		double detail = cfg.rDetailDistance * zoomBoost(cfg) * Math.clamp(Math.round(px / 771.0 * 4) / 4.0, 1.0, 2.0);
		clipRadius = Math.max(0, (mc.options.getEffectiveRenderDistance() - 1) * 16);
		growth = cfg.rDropoff.growth;
		minLevel = cfg.rMinLevel;
		for (int i = 0; i < growPow.length; i++) growPow[i] = Math.pow(growth, i);
		// Adaptive quality protects FPS by pulling the coarser rings in, never the zone around you: the finest-detail
		// radius shrinks by at most 15%, and every ring stays beyond the one before it.
		double q = Math.max(quality, 0.5);
		splitD[0] = detail * (0.85 + 0.15 * quality);
		for (int i = 1; i < splitD.length; i++) splitD[i] = Math.max(detail * growPow[i] * q, splitD[i - 1] * 1.2);

		// ---- Select nodes ----
		// The selection only changes when the camera moves a little, the settings change, or some LOD data or GPU
		// memory changed. Otherwise last frame's list is still right, which saves walking thousands of nodes per frame.
		long epoch = world.epoch.get() * 31 + renderEpoch;
		double mdx = camX - selX, mdy = camY - selY, mdz = camZ - selZ;
		boolean chunks = chunksChanged(level);
		long nowSel = System.currentTimeMillis();
		// LOD data / GPU changes come every frame while loading: reselect for them at most every 100 ms (a full tree walk).
		boolean reselect = (epoch != selEpoch && nowSel - selTime >= 100) || mdx * mdx + mdy * mdy + mdz * mdz >= 16.0 || detail != selDetail || quality != selQuality
			|| lodRadius != selRadius || clipRadius != selClip || zoom != selZoom || borderOn != selBorder
			|| chunks
			|| (zoom < 0.85 && Math.abs(fwdX - selFx) + Math.abs(fwdZ - selFz) > 0.12);
		if (reselect) {
			selEpoch = epoch; selTime = nowSel; selX = camX; selY = camY; selZ = camZ; selDetail = detail; selQuality = quality; selRadius = lodRadius;
			selClip = clipRadius; selZoom = zoom; selBorder = borderOn; selFx = fwdX; selFz = fwdZ;
			int scx = (int) Math.floor(camX / 16), scz = (int) Math.floor(camZ / 16);
			if (scx != scanCX || scz != scanCZ || clipRadius != scanClip || loadedN == 0) {
				scanCX = scx; scanCZ = scz; scanClip = clipRadius;
				scanLoaded(level);
			}
			draw.clear();
			drawClip.clear();
			int top = 0;
			while (top < NodeKey.MAX_LEVEL && splitDistance(top + 1, detail) < lodRadius) top++;
			int span = NodeKey.span(top);
			int x0 = (int) Math.floor((camX - lodRadius) / span), x1 = (int) Math.floor((camX + lodRadius) / span);
			int z0 = (int) Math.floor((camZ - lodRadius) / span), z1 = (int) Math.floor((camZ + lodRadius) / span);
			for (int x = x0; x <= x1; x++) {
				for (int z = z0; z <= z1; z++) {
					select(world, top, x, z, lodRadius, detail);
				}
			}
		}

		long t1 = System.nanoTime();
		uploadMeshes(world, cfg);
		compact();
		long t2 = System.nanoTime();
		buildCommands(world, camera, level, lodRadius);
		long t3 = System.nanoTime();
		world.maintain(lodRadius, detail, growth);
		active = batchCount > 0;
		// Worst render-thread LOD frame and its parts, to find what stutters (shown in F3 info and the memory log).
		double all = (System.nanoTime() - t0) / 1e6;
		if (all > worstMs) {
			worstMs = all;
			worstSel = (t1 - t0) / 1e6;
			worstUp = (t2 - t1) / 1e6;
			worstCmd = (t3 - t2) / 1e6;
		}
		if (all > 8) slowFrames++;
	}

	public double worstMs, worstSel, worstUp, worstCmd;
	public int slowFrames;

	public String timing() {
		return String.format("worst LOD frame %.1f ms (select %.1f, upload %.1f, commands %.1f), %d frames over 8 ms",
			worstMs, worstSel, worstUp, worstCmd, slowFrames);
	}

	/**
	 * Extra detail distance while zoomed in. Zooming makes terrain bigger on screen, so it needs finer LODs, but the
	 * cost grows with the square of the boost; it is therefore capped, and the cap backs off at once when the quad
	 * count goes over budget or frames take too long (the slow adaptive-quality loop is too late for a zoom).
	 */
	private double zoomCap = 3.0;

	private double zoomBoost(FarViewConfig cfg) {
		if (zoom >= 1.0) return 1.0;
		double over = (double) statQuads / Math.max(1, cfg.rQuadBudget);
		double target = 1000.0 / Math.max(20, cfg.targetFps);
		if (over > 1.0 || FarView.frameTimeMs() > target * 1.25) zoomCap = Math.max(1.0, zoomCap * 0.93);
		else if (over < 0.7 && FarView.frameTimeMs() < target) zoomCap = Math.min(4.0, zoomCap * 1.01);
		double boost = Math.min(1.0 / zoom, zoomCap);
		// Steps, so the selection is not redone every frame while the zoom animates.
		return Math.max(1.0, Math.round(boost * 4.0) / 4.0);
	}

	private void updateOrigin(LodWorld world) {
		int ox = LodMesher.snapOrigin(camX), oz = LodMesher.snapOrigin(camZ);
		int threshold = NodeKey.span(NodeKey.MAX_LEVEL) * 3 / 4;
		if (originX == Integer.MIN_VALUE) {
			originX = ox;
			originZ = oz;
			originId = 1;
			world.setOrigin(originX, originZ, originId);
		} else if (Math.abs(camX - originX) > threshold || Math.abs(camZ - originZ) > threshold) {
			prevOriginX = originX;
			prevOriginZ = originZ;
			prevOriginId = originId;
			originX = ox;
			originZ = oz;
			originId++;
			world.setOrigin(originX, originZ, originId);
			world.remeshAll();
		}
	}

	private int quadBytes = Mesh.QUAD_BYTES;
	private int spriteTableVersion = -1;

	/** The GPU geometry format changed: drop every uploaded mesh and build them again. */
	private void rebuildGpu(LodWorld world) {
		for (LodNode n : new ArrayList<>(onGpu)) {
			freeGpu(n);
			n.gpuVersion = -1;
		}
		onGpu.clear();
		arena.reset();
		if (world != null) world.remeshAll();
		FarView.LOG.info("LOD geometry format changed ({} bytes per quad); rebuilding meshes", backend.quadBytes());
	}

	private long maxGpuBytes(FarViewConfig cfg) {
		// Shader-pack geometry is 13x larger per quad; allow it more room so the same distance still fits.
		if (quadBytes == Mesh.QUAD_BYTES) return cfg.rMaxGpuBytes;
		if (!dev.farview.platform.DeviceProfile.get().isMobile()) return cfg.rMaxGpuBytes * 3;
		// Phones: GPU memory is system RAM, so only allow what the quad budget needs (drawn nodes plus parents
		// and off-screen ones, about 3x), within the old limit.
		return Math.min(cfg.rMaxGpuBytes * 3, Math.max(cfg.rMaxGpuBytes, cfg.rQuadBudget * quadBytes * 3));
	}

	private boolean drawable(LodNode n) {
		return n.gpuVersion >= 0 && (n.meshEmpty || n.gpuOrigin == originId || n.gpuOrigin == prevOriginId);
	}

	private double horizDist(int level, int x, int z) {
		int span = NodeKey.span(level);
		double minX = (double) x * span, minZ = (double) z * span;
		double dx = Math.max(0, Math.max(minX - camX, camX - (minX + span)));
		double dz = Math.max(0, Math.max(minZ - camZ, camZ - (minZ + span)));
		return Math.sqrt(dx * dx + dz * dz);
	}

	/** 3D distance from the camera to the node's box; height is known once it has geometry, else 0 (finer, safe). */
	private double boxDist(LodNode n, double horiz) {
		if (n.gpuVersion < 0 || n.meshEmpty) return horiz;
		double dy = Math.max(0, Math.max(n.minY - camY, camY - n.maxY));
		return Math.sqrt(horiz * horiz + dy * dy);
	}

	private double farthestCorner(int level, int x, int z) {
		int span = NodeKey.span(level);
		double minX = (double) x * span, minZ = (double) z * span;
		double dx = Math.max(Math.abs(camX - minX), Math.abs(camX - (minX + span)));
		double dz = Math.max(Math.abs(camZ - minZ), Math.abs(camZ - (minZ + span)));
		return Math.sqrt(dx * dx + dz * dz);
	}

	/** True if this area needs nothing from us: out of range, or fully covered by vanilla terrain. */
	private boolean covered(int level, int x, int z, int lodRadius) {
		if (borderOn) {
			int span = NodeKey.span(level);
			double minX = (double) x * span, minZ = (double) z * span;
			if (minX >= bMaxX || minX + span <= bMinX || minZ >= bMaxZ || minZ + span <= bMinZ) return true;
		}
		if (horizDist(level, x, z) > lodRadius) return true;
		// Vanilla only draws what is within its (spherical) render distance. High above the ground the terrain below
		// is out of that range, so only skip areas when the camera is low enough for vanilla to be drawing them.
		return clipRadius > 0 && camY < 64 + clipRadius * 0.5 && farthestCorner(level, x, z) < clipRadius && !missingChunk(level, x, z);
	}

	// Which chunks inside the vanilla render distance the client has: only those are drawn by vanilla. Chunks it never
	// got (server view distance lower than yours, or stuck) would otherwise be a permanent hole: LODs fill them instead.
	private boolean[] loaded = new boolean[0];
	private long nextChunkCheck;

	/** Rescans which chunks vanilla can draw (at most twice a second); true if that changed. */
	private boolean chunksChanged(ClientLevel lvl) {
		long now = System.currentTimeMillis();
		if (now < nextChunkCheck) return false;
		nextChunkCheck = now + 500;
		int scx = (int) Math.floor(camX / 16), scz = (int) Math.floor(camZ / 16);
		boolean moved = scx != scanCX || scz != scanCZ || clipRadius != scanClip;
		scanCX = scx; scanCZ = scz; scanClip = clipRadius;
		return scanLoaded(lvl) || moved;
	}
	private int loadedX0, loadedZ0, loadedN;
	private final net.minecraft.core.BlockPos.MutableBlockPos scanPos = new net.minecraft.core.BlockPos.MutableBlockPos();

	/** A chunk counts only once vanilla (or Sodium) has built its surface section: before that it draws nothing there. */
	private boolean scanLoaded(ClientLevel lvl) {
		int r = clipRadius / 16 + 1;
		int n = 2 * r + 1, x0 = (int) Math.floor(camX / 16) - r, z0 = (int) Math.floor(camZ / 16) - r;
		boolean changed = n != loadedN || x0 != loadedX0 || z0 != loadedZ0;
		loadedN = n; loadedX0 = x0; loadedZ0 = z0;
		if (loaded.length < n * n) loaded = new boolean[n * n];
		for (int j = 0; j < n; j++)
			for (int i = 0; i < n; i++) {
				int cx = x0 + i, cz = z0 + j;
				boolean ok = lvl.getChunkSource().hasChunk(cx, cz);
				if (ok) {
					int bx = cx * 16 + 8, bz = cz * 16 + 8;
					int y = Math.max(lvl.getMinY(), lvl.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, bx, bz) - 1);
					ok = dev.farview.v.Compat.sectionReady(scanPos.set(bx, y, bz));
				}
				if (loaded[j * n + i] != ok) { loaded[j * n + i] = ok; changed = true; }
			}
		return changed;
	}

	/** True if a chunk of this node inside the vanilla render distance is not loaded on the client. */
	private boolean missingChunk(int level, int x, int z) {
		int span = NodeKey.span(level);
		long minX = (long) x * span, minZ = (long) z * span;
		int c0x = (int) Math.max(loadedX0, Math.floorDiv(minX, 16)), c1x = (int) Math.min(loadedX0 + loadedN - 1, Math.floorDiv(minX + span - 1, 16));
		int c0z = (int) Math.max(loadedZ0, Math.floorDiv(minZ, 16)), c1z = (int) Math.min(loadedZ0 + loadedN - 1, Math.floorDiv(minZ + span - 1, 16));
		double r2 = (double) clipRadius * clipRadius;
		for (int cz = c0z; cz <= c1z; cz++) {
			for (int cx = c0x; cx <= c1x; cx++) {
				double dx = cx * 16 + 8 - camX, dz = cz * 16 + 8 - camZ;
				if (dx * dx + dz * dz < r2 && !loaded[(cz - loadedZ0) * loadedN + (cx - loadedX0)]) return true;
			}
		}
		return false;
	}

	private int[] order = new int[1024];
	private long[] sortKeys = new long[1024];
	private boolean borderOn;
	private double bMinX, bMaxX, bMinZ, bMaxZ;

	// ---- Adaptive quality ----
	/** 0.5 .. 1.0: how much of the configured detail distance is used right now. */
	private double quality = 1.0;
	private int govFrames;
	public double quality() { return quality; }

	private void govern(FarViewConfig cfg) {
		if (!cfg.adaptiveQuality) {
			quality = 1.0;
			return;
		}
		// Slow and with a dead band: with vsync, frame times snap to multiples of the refresh interval, and changing the
		// detail every few frames would itself cause stutter (every change re-selects and reloads many nodes).
		if (++govFrames < 45) return;
		govFrames = 0;
		double target = 1000.0 / Math.max(20, cfg.targetFps);
		double ft = FarView.frameTimeMs();
		double qr = (double) statQuads / Math.max(1, cfg.rQuadBudget);
		double s = quality;
		// With a shader pack the pack sets the frame time, not the LODs: coarser LODs would only look worse, so
		// only the LOD quad count counts there.
		boolean pack = quadBytes != Mesh.QUAD_BYTES;
		boolean slow = !pack && ft > target * 1.2, fast = pack || ft < target * 1.05;
		if (slow || qr > 1.15) s -= qr > 1.6 ? 0.2 : 0.1;
		else if (fast && qr < 0.8) s += 0.05;
		quality = Math.clamp(Math.round(s * 10) / 10.0, 0.5, 1.0);
	}

	private long selEpoch = -1, renderEpoch, selTime;
	private int scanCX = Integer.MIN_VALUE, scanCZ, scanClip = -1;
	private double selQuality, selX, selY, selZ, selDetail, selZoom, selFx, selFz;
	private int selRadius, selClip;
	private boolean selBorder;
	private final double[] growPow = new double[NodeKey.MAX_LEVEL + 2];
	private final double[] splitD = new double[NodeKey.MAX_LEVEL + 2];

	private double growth = 2.0;
	private int minLevel;

	/** Nodes of this level split into finer children closer than this (blocks). Set by the detail drop-off. */
	private double splitDistance(int level, double detail) {
		return splitD[Math.clamp(level - 1, 0, splitD.length - 1)];
	}

	private double zoom = 1.0, fwdX, fwdZ, halfView = 3.2;

	/** While zoomed: is this area out of the horizontal view cone (so it can stay coarse)? */
	private boolean outOfView(int level, int x, int z) {
		int span = NodeKey.span(level);
		double dx = (x + 0.5) * span - camX, dz = (z + 0.5) * span - camZ;
		double d = Math.hypot(dx, dz);
		double rad = span * 0.75;
		if (d <= rad * 2) return false;
		double cos = (dx * fwdX + dz * fwdZ) / d;
		double ang = Math.acos(Math.clamp(cos, -1, 1));
		return ang > halfView + Math.asin(Math.min(1, rad / d));
	}

	private void select(LodWorld world, int level, int x, int z, int lodRadius, double detail) {
		if (covered(level, x, z, lodRadius)) return;
		long key = NodeKey.of(level, x, z);
		LodNode n = world.node(key);
		double hd = horizDist(level, x, z), dist = boxDist(n, hd);
		double prio = dist / NodeKey.span(level);

		// Hysteresis: once split, a node only merges back 15% further out, so walking along the boundary does
		// not make terrain pop back and forth between two detail levels every few steps.
		double limit = splitDistance(level, detail) * (n.wasSplit ? 1.15 : 1.0);
		boolean split = level > minLevel && dist < limit && !(zoom < 0.85 && outOfView(level, x, z));
		n.wasSplit = split;
		if (split) {
			boolean ready = true;
			for (int i = 0; i < 4; i++) {
				int cx = (x << 1) | (i & 1), cz = (z << 1) | (i >> 1);
				if (covered(level - 1, cx, cz, lodRadius)) continue;
				LodNode c = world.node(NodeKey.of(level - 1, cx, cz));
				if (!drawable(c)) {
					ready = false;
					world.request(c, boxDist(c, horizDist(level - 1, cx, cz)) / NodeKey.span(level - 1));
				}
			}
			if (ready) {
				n.lastTouched = System.currentTimeMillis();
				for (int i = 0; i < 4; i++) select(world, level - 1, (x << 1) | (i & 1), (z << 1) | (i >> 1), lodRadius, detail);
				return;
			}
		}
		world.request(n, prio);
		if (drawable(n) && !n.meshEmpty) {
			draw.add(n);
			drawClip.add(clipRadius > 0 && hd < clipRadius && !missingChunk(level, x, z));
		}
	}

	private void uploadMeshes(LodWorld world, FarViewConfig cfg) {
		for (LodNode n; (n = world.meshReady.poll()) != null; ) {
			if (!n.inUpload) {
				n.inUpload = true;
				uploadQueue.add(n);
			}
		}
		if (uploadQueue.isEmpty()) {
			statUploadsKb = 0;
			return;
		}
		// Nearest first.
		// Keys once per node (not a sqrt per compare): distance/span quantized high, queue index low 24 bits.
		int qn = uploadQueue.size();
		if (sortKeys.length < qn) sortKeys = new long[Math.max(qn, sortKeys.length * 2)];
		for (int k = 0; k < qn; k++) {
			LodNode u = uploadQueue.get(k);
			sortKeys[k] = ((long) (horizDist(u.level, u.x, u.z) / u.span() * 256.0) << 24) | k;
		}
		java.util.Arrays.sort(sortKeys, 0, qn);
		List<LodNode> sorted = new ArrayList<>(qn);
		for (int k = 0; k < qn; k++) sorted.add(uploadQueue.get((int) (sortKeys[k] & 0xFFFFFF)));
		uploadQueue.clear();
		uploadQueue.addAll(sorted);
		long budget = cfg.rUploadBudget, spent = 0;
		// Also a time cap: with vsync a single slow frame is a visible stutter, so uploads never take more than ~1.5 ms.
		long deadline = System.nanoTime() + 1_500_000L;
		int i = 0;
		boolean full = false;
		for (; i < uploadQueue.size(); i++) {
			if (spent > 0 && System.nanoTime() > deadline) break;
			LodNode n = uploadQueue.get(i);
			Mesh m;
			synchronized (n) {
				m = n.pendingMesh;
				n.pendingMesh = null;
			}
			if (m == null || n.removed) {
				if (m != null) m.free();
				continue;
			}
			if (m.originId != originId || m.dataVersion < n.gpuVersion) {
				m.free();
				continue;
			}
			long bytes = (long) m.quads * quadBytes;
			if (spent > 0 && spent + bytes > budget) {
				// Out of budget this frame: put it back unless a newer one arrived meanwhile.
				synchronized (n) {
					if (n.pendingMesh == null) n.pendingMesh = m;
					else m.free();
				}
				break;
			}
			if ((full && bytes > 0) || !place(n, m, cfg)) {
				full = true;
				// GPU budget full and nothing can be evicted: drop this and the rest (farther) of this frame's meshes;
				// they are meshed again after a pause. Holding them would pile up native memory.
				m.free();
				statDroppedFull++;
				n.retryAfter = System.currentTimeMillis() + 3000;
				continue;
			}
			spent += bytes;
			m.free();
		}
		statUploadsKb = (int) (spent / 1024);
		// Keep the ones we did not get to (they still hold their pending mesh).
		for (int j = 0; j < i; j++) uploadQueue.get(j).inUpload = false;
		List<LodNode> rest = new ArrayList<>(uploadQueue.subList(i, uploadQueue.size()));
		uploadQueue.clear();
		for (LodNode n : rest) {
			if (n.pendingMesh != null && !n.removed) uploadQueue.add(n);
			else n.inUpload = false;
		}
	}

	private boolean place(LodNode n, Mesh m, FarViewConfig cfg) {
		long bytes = (long) m.quads * quadBytes;
		long off = -1;
		if (bytes > 0) {
			off = allocate(bytes, cfg);
			if (off < 0) return false;
			java.nio.ByteBuffer data = backend.expand(m.data, m.quads);
			int pad = (int) (Arena.round(bytes) - bytes);
			if (pad > 0) {
				// One write per node (data and zero padding together) keeps driver work and stalls down.
				int need = data.remaining() + pad;
				if (padBuf.capacity() < need) {
					MemoryUtil.memFree(padBuf);
					padBuf = MemoryUtil.memAlloc(Math.max(need, padBuf.capacity() * 2));
				}
				padBuf.clear();
				padBuf.put(data.duplicate()).put(ZEROS.duplicate().limit(pad)).flip();
				data = padBuf;
			}
			backend.upload(off, data);
		}
		freeGpu(n);
		n.gpuOffset = off;
		n.gpuBytes = bytes;
		n.meshEmpty = bytes == 0;
		int start = 0;
		for (int f = 0; f < LodMesher.GROUPS; f++) {
			n.faceStart[f] = start;
			n.faceCount[f] = m.faceCount[f];
			start += m.faceCount[f];
		}
		n.minY = m.minY;
		n.maxY = m.maxY;
		n.gpuVersion = m.dataVersion;
		n.gpuOrigin = m.originId;
		renderEpoch++;
		if (bytes > 0) onGpu.add(n);
		return true;
	}

	private long allocate(long bytes, FarViewConfig cfg) {
		if (arena.size() == 0) {
			long init = Math.max(cfg.rInitialGpuBytes, Arena.round(bytes) * 4);
			if (!backend.resizeArena(init, 0)) return -1;
			arena.grow(init);
		}
		long off = arena.alloc(bytes);
		if (off >= 0) return off;
		long max = maxGpuBytes(cfg);
		if (arena.size() < max) {
			long newSize = Math.min(max, Math.max(arena.size() + Arena.round(bytes), arena.size() * 5 / 4));
			if (backend.resizeArena(newSize, arena.highWater())) {
				arena.grow(newSize);
				off = arena.alloc(bytes);
				if (off >= 0) return off;
			}
		}
		// Full: evict nodes nobody needed for 2 s (lastTouched also covers parents whose children are drawn, so
		// the coarse fallback stays), farthest first.
		long cutoff = System.currentTimeMillis() - 2000;
		List<LodNode> victims = new ArrayList<>();
		for (LodNode o : onGpu) if (o.lastTouched < cutoff) victims.add(o);
		victims.sort((a, b) -> Double.compare(horizDist(b.level, b.x, b.z), horizDist(a.level, a.x, a.z)));
		for (LodNode v : victims) {
			statEvicted++;
			freeGpu(v);
			v.gpuVersion = -1;
			off = arena.alloc(bytes);
			if (off >= 0) return off;
		}
		return -1;
	}

	/** Move high nodes down into free gaps, ~1 MB per frame, so neighbours merge into fewer draws and the arena stops growing. */
	private long compactIdleUntil;

	private void compact() {
		if (arena.freeBlocks() <= 32 || System.currentTimeMillis() < compactIdleUntil) return;
		// Highest first; a node too big for any lower gap is skipped, not a stop (first-fit leaves odd-sized gaps).
		List<LodNode> byOff = new ArrayList<>(onGpu);
		byOff.sort((x, y) -> Long.compare(y.gpuOffset, x.gpuOffset));
		long budget = 1 << 20;
		int tries = 256;
		compactIdleUntil = System.currentTimeMillis() + 2000; // back off unless something moves
		for (LodNode o : byOff) {
			if (budget <= 0 || tries-- <= 0 || o.gpuOffset < 0) return;
			if (o.gpuBytes <= 0) continue;
			long to = arena.lower(o.gpuOffset, o.gpuBytes);
			if (to < 0) continue;
			if (!backend.move(o.gpuOffset, to, Arena.round(o.gpuBytes))) { arena.free(to, o.gpuBytes); return; }
			arena.free(o.gpuOffset, o.gpuBytes);
			o.gpuOffset = to; // no renderEpoch bump: buildCommands reads and sorts live offsets every frame
			budget -= o.gpuBytes;
			compactIdleUntil = 0;
		}
	}

	private void freeGpu(LodNode n) {
		renderEpoch++;
		if (n.gpuOffset >= 0 && n.gpuBytes > 0) {
			arena.free(n.gpuOffset, n.gpuBytes);
		}
		n.gpuOffset = -1;
		n.gpuBytes = 0;
		onGpu.remove(n);
	}

	private void freeEvicted(LodWorld world) {
		if (world == null) return;
		for (LodNode n; (n = world.evicted.poll()) != null; ) {
			freeGpu(n);
			n.gpuVersion = -1;
			Mesh m;
			synchronized (n) {
				m = n.pendingMesh;
				n.pendingMesh = null;
			}
			if (m != null) m.free();
		}
	}

	private void buildCommands(LodWorld world, Camera camera, ClientLevel level, int lodRadius) {
		Minecraft mc = Minecraft.getInstance();
		camera.getViewRotationMatrix(viewRot);
		float aspect = (float) mc.getWindow().getWidth() / Math.max(1, mc.getWindow().getHeight());
		cullProj.setPerspective((float) Math.toRadians(camera.getFov()) * 1.05f, aspect, 0.05f, lodRadius * 1.5f + 512f);
		cullProj.mul(viewRot);
		frustum.set(cullProj);

		// Without GPU multi-draw (e.g. GLES translation layers) every command is a real draw call: draw whole
		// nodes and merge nodes that are adjacent in GPU memory, instead of culling individual face groups.
		boolean perNode = backend.perNodeDraws();
		boolean fewDraws = !perNode && !(backend.supportsIndirect() && FarView.config().allowIndirectDraw);
		// Near to far: lets early depth rejection skip hidden far geometry (Adreno LRZ, desktop early-Z).
		int n = draw.size();
		if (order.length < n) order = new int[Math.max(n, order.length * 2)];
		if (sortKeys.length < n) sortKeys = new long[Math.max(n, sortKeys.length * 2)];
		// Primitive sort: key = (distance or gpu offset) in the high bits, node index in the low 20 bits.
		for (int i = 0; i < n; i++) {
			LodNode d = draw.get(i);
			long k = fewDraws ? Math.max(0, d.gpuOffset) / Arena.ALIGN : (long) (horizDist(d.level, d.x, d.z) * 16.0);
			sortKeys[i] = (k << 20) | i;
		}
		java.util.Arrays.sort(sortKeys, 0, n);
		for (int i = 0; i < n; i++) order[i] = (int) (sortKeys[i] & 0xFFFFF);

		// Absolute puts are bounds-checked against the limit, which the previous frame shrank.
		uniforms.clear();
		lastCmdEnd = -1;
		cmdTag = 4;
		int cmd = 0;
		statDrawn = 0;
		java.util.Arrays.fill(statLevelNodes, 0);
		java.util.Arrays.fill(statLevelNear, Double.MAX_VALUE);
		statCulled = 0;
		statQuads = 0;
		batchCount = 0;
		// Frustum test once per node; 0 = culled, otherwise bits of visible face groups.
		if (visMask.length < n) visMask = new int[Math.max(n, visMask.length * 2)];
		long nowMs = System.currentTimeMillis();
		for (int i = 0; i < n; i++) {
			LodNode d = draw.get(i);
			if (d.gpuOffset < 0) { visMask[i] = 0; continue; } // evicted since the (throttled) last selection
			float minX = (float) (d.minBlockX() - camX), minZ = (float) (d.minBlockZ() - camZ);
			float maxX = minX + d.span(), maxZ = minZ + d.span();
			float minY = (float) (d.minY - camY), maxY = (float) (d.maxY + 1 - camY);
			if (!frustum.testAab(minX, minY, minZ, maxX, maxY, maxZ)) {
				statCulled++;
				visMask[i] = 0;
				continue;
			}
			d.lastDrawnFrame = frame;
			d.lastTouched = nowMs; // on screen: never evicted by the memory cap
			statDrawn++;
			statLevelNodes[d.level]++;
			statLevelNear[d.level] = Math.min(statLevelNear[d.level], horizDist(d.level, d.x, d.z));
			visMask[i] = (maxY > 0 ? 1 : 0)   // DOWN faces are visible from below
				| (minY < 0 ? 2 : 0)          // UP faces visible from above
				| (maxZ > 0 ? 4 : 0)          // NORTH (-Z) faces visible when the camera is at smaller z
				| (minZ < 0 ? 8 : 0)          // SOUTH
				| (maxX > 0 ? 16 : 0)         // WEST
				| (minX < 0 ? 32 : 0)         // EAST
				| 64                          // water: drawn from both sides
				| (1 << 30);                  // marks "not culled"
		}
		boolean seeThrough = FarView.config().rTransparentWater;
		// Batch order: opaque first, then water. Within each: [current origin, no clip], [current, clip],
		// [previous, no clip], [previous, clip].
		for (int water = 0; water < 2; water++) {
			for (int pass = 0; pass < 4; pass++) {
				int wantOrigin = pass < 2 ? originId : prevOriginId;
				boolean wantClip = (pass & 1) == 1;
				if (wantOrigin < 0) continue;
				int first = cmd;
				lastCmdEnd = -1;
				for (int oi = 0; oi < n; oi++) {
					int i = order[oi];
					int vis = visMask[i];
					if (vis == 0) continue;
					LodNode d = draw.get(i);
					if (d.gpuOrigin != wantOrigin || drawClip.get(i) != wantClip) continue;
					curNode = i;
					int base;
					if (perNode) {
						// Each node is its own vertex range: never merge across nodes.
						lastCmdEnd = -1;
						cmdTag = (int) (d.gpuOffset / Arena.ALIGN);
						base = 0;
					} else {
						base = (int) (d.gpuOffset / quadBytes);
					}
					int wStart = d.faceStart[LodMesher.WATER_GROUP], wCount = d.faceCount[LodMesher.WATER_GROUP];
					if (water == 1) {
						if (wCount > 0) {
							statQuads += wCount;
							cmd = addCommand(cmd, base + wStart, wCount);
						}
						continue;
					}
					if (fewDraws) {
						// Whole opaque range; with no water, the whole allocation (the zero-filled padding quads
						// have no area and draw nothing) so neighbouring nodes in memory merge into one draw.
						int total = wCount == 0 ? (int) (Arena.round(d.gpuBytes) / quadBytes) : wStart;
						statQuads += wStart;
						if (total > 0) cmd = addCommand(cmd, base, total);
						continue;
					}
					int runFirst = -1, runCount = 0;
					for (int f = 0; f < 6; f++) {
						int c = d.faceCount[f];
						if (c == 0 || (vis & (1 << f)) == 0) continue;
						int fi = base + d.faceStart[f];
						statQuads += c;
						if (runFirst >= 0 && runFirst + runCount == fi) {
							runCount += c;
						} else {
							if (runFirst >= 0) cmd = addCommand(cmd, runFirst, runCount);
							runFirst = fi;
							runCount = c;
						}
					}
					if (runFirst >= 0) cmd = addCommand(cmd, runFirst, runCount);
				}
				if (cmd > first) {
					RenderBackend.Batch b = batches[batchCount];
					b.uniformSlot = batchCount;
					b.clip = wantClip;
					b.water = water == 1 && seeThrough;
					b.firstCommand = first;
					b.commandCount = cmd - first;
					int bx = pass < 2 ? originX : prevOriginX, bz = pass < 2 ? originZ : prevOriginZ;
					b.ox = (float) (bx - camX);
					b.oy = (float) -camY;
					b.oz = (float) (bz - camZ);
					writeUniforms(batchCount, bx, bz, level);
					batchCount++;
				}
			}
		}
		statCommands = cmd;
		if (batchCount == 0) return;

		commands.clear();
		for (int i = 0; i < cmd * 4; i++) commands.putInt(cmdArray[i]);
		commands.flip();
		uniforms.position(0).limit(batchCount * RenderBackend.UNIFORM_SLOT);
		backend.prepareFrame(uniforms, batchCount, commands, cmd);
		int maxQuads = 0;
		for (int i = 0; i < cmd; i++) maxQuads = Math.max(maxQuads, cmdArray[i * 4 + 1]);
		backend.prepareBatches(batches, batchCount, viewRot, maxQuads);
	}

	/** Word 0 of new commands: 4 corners for instanced draws, or the node offset for per-node draws. */
	private int cmdTag = 4;

	private int[] visMask = new int[256];

	private int lastCmdEnd = -1;

	/** Draw-list index of each command's node (commands never span nodes in per-node mode). */
	private int[] cmdNode = new int[4096];
	private int curNode;

	private int addCommand(int cmd, int firstInstance, int count) {
		if (firstInstance == lastCmdEnd && cmd > 0) {
			// Contiguous with the previous command: extend it instead of adding a draw.
			cmdArray[(cmd - 1) * 4 + 1] += count;
			lastCmdEnd += count;
			return cmd;
		}
		lastCmdEnd = firstInstance + count;
		if ((cmd + 1) * 4 > cmdArray.length) {
			cmdArray = java.util.Arrays.copyOf(cmdArray, cmdArray.length * 2);
			cmdNode = java.util.Arrays.copyOf(cmdNode, cmdArray.length / 4);
			MemoryUtil.memFree(commands);
			commands = MemoryUtil.memAlloc(cmdArray.length * 4);
		}
		int o = cmd * 4;
		cmdArray[o] = cmdTag;
		cmdArray[o + 1] = count;
		cmdArray[o + 2] = 0;
		cmdArray[o + 3] = firstInstance;
		cmdNode[cmd] = curNode;
		return cmd + 1;
	}

	private void writeUniforms(int slot, int ox, int oz, ClientLevel level) {
		int base = slot * RenderBackend.UNIFORM_SLOT;
		viewRot.get(base, uniforms);
		uniforms.putFloat(base + 64, (float) (ox - camX));
		uniforms.putFloat(base + 68, (float) -camY);
		uniforms.putFloat(base + 72, (float) (oz - camZ));
		uniforms.putFloat(base + 76, clipRadius);
		boolean sky = level.dimensionType().hasSkyLight();
		float day = sky ? Math.clamp(1.0f - level.getSkyDarken() / 12.0f, 0.12f, 1.0f) : 0.0f;
		float ambient = sky ? 0.06f : (level.dimensionType().hasCeiling() ? 0.32f : 0.45f);
		uniforms.putFloat(base + 80, day);
		uniforms.putFloat(base + 84, ambient);
		// Blocks per pixel at which textures start fading to their average colour: with mipmaps the texture
		// stays clean until a block is about a pixel; without them it would shimmer much sooner.
		uniforms.putFloat(base + 88, Minecraft.getInstance().options.mipmapLevels().get() > 0 ? 0.5f : 0.08f);
		// Push LOD geometry 0.02% further from the eye: same screen position, slightly deeper, so real
		// terrain always wins depth ties where both overlap.
		uniforms.putFloat(base + 92, 1.0002f);
		FarViewConfig cfg = FarView.config();
		uniforms.putFloat(base + 96, spriteTableVersion >= 0 ? cfg.rTextureStrength : 0.0f);
		uniforms.putFloat(base + 100, cfg.waterAlpha());
		uniforms.putFloat(base + 104, cfg.rShading);
		uniforms.putFloat(base + 108, BlockColors.waterTextureAlpha);
	}

	/** Called from the version hook inside (or right after) the opaque terrain pass. */
	/** Opaque terrain phase: opaque LODs, plus water unless it goes in the translucent phase. */
	public void draw(Object pass) {
		if (!active || batchCount == 0) return;
		boolean split = backend.waterInTranslucentPhase();
		waterPending = split;
		backend.draw(pass, batches, batchCount, cmdArray, split ? RenderBackend.PHASE_OPAQUE : RenderBackend.PHASE_ALL);
	}

	/** Translucent terrain phase: see-through LOD water, drawn before (behind) the real water. */
	public void drawWater(Object pass) {
		if (!active || batchCount == 0 || !waterPending) return;
		waterPending = false;
		backend.draw(pass, batches, batchCount, cmdArray, RenderBackend.PHASE_WATER);
	}

	private boolean waterPending;

	/** Called from Iris' shadow pass: draw the LODs that are away from the real chunks into the shadow map. */
	public void drawShadow(org.joml.Matrix4f modelView, org.joml.Matrix4f projection, double cx, double cy, double cz) {
		if (!active || batchCount == 0 || !FarView.config().lodShadows) return;
		if (!backend.perNodeDraws()) {
			backend.drawShadow(batches, batchCount, cmdArray, modelView, projection, (float) (camX - cx), (float) (camY - cy), (float) (camZ - cz));
			return;
		}
		// The shadow map only covers the pack's shadow distance: drop nodes outside the shadow frustum, which
		// otherwise cost a draw call each out to the full LOD distance.
		shadowFrustum.set(shadowMvp.set(projection).mul(modelView));
		shadowFilter(shadowFrustum, cx, cy, cz);
		if (shadowBatchCount > 0)
			backend.drawShadow(shadowBatches, shadowBatchCount, shadowCmds, modelView, projection, (float) (camX - cx), (float) (camY - cy), (float) (camZ - cz));
	}

	private final Matrix4f shadowMvp = new Matrix4f();
	private final FrustumIntersection shadowFrustum = new FrustumIntersection();
	private final RenderBackend.Batch[] shadowBatches = new RenderBackend.Batch[8];
	private int shadowBatchCount;
	private int[] shadowCmds = new int[4 * 1024];

	/** Copies the opaque, unclipped commands whose node is in the frustum (boxes relative to cx/cy/cz) into shadowCmds/shadowBatches. */
	int shadowFilter(FrustumIntersection f, double cx, double cy, double cz) {
		int out = 0;
		shadowBatchCount = 0;
		for (int b = 0; b < batchCount; b++) {
			RenderBackend.Batch src = batches[b];
			if (src.water || src.clip) continue;
			int first = out, lastNode = -1;
			boolean lastVis = false;
			for (int c = src.firstCommand, e = c + src.commandCount; c < e; c++) {
				int ni = cmdNode[c];
				if (ni != lastNode) {
					lastNode = ni;
					LodNode d = draw.get(ni);
					float x0 = (float) (d.minBlockX() - cx), z0 = (float) (d.minBlockZ() - cz);
					lastVis = f.testAab(x0, (float) (d.minY - cy), z0, x0 + d.span(), (float) (d.maxY + 1 - cy), z0 + d.span());
				}
				if (!lastVis) continue;
				if ((out + 1) * 4 > shadowCmds.length) shadowCmds = java.util.Arrays.copyOf(shadowCmds, shadowCmds.length * 2);
				System.arraycopy(cmdArray, c * 4, shadowCmds, out * 4, 4);
				out++;
			}
			if (out == first) continue;
			RenderBackend.Batch dst = shadowBatches[shadowBatchCount];
			if (dst == null) dst = shadowBatches[shadowBatchCount] = new RenderBackend.Batch();
			dst.uniformSlot = src.uniformSlot;
			dst.clip = false;
			dst.water = false;
			dst.ox = src.ox; dst.oy = src.oy; dst.oz = src.oz;
			dst.firstCommand = first;
			dst.commandCount = out - first;
			shadowBatchCount++;
		}
		return out;
	}

	private long lastMemLog;
	private int statEvicted, statDroppedFull;

	/** One line every 60 s so a log shows at once whether anything keeps growing. */
	private void logMemory(LodWorld world) {
		long now = System.currentTimeMillis();
		if (world == null || now - lastMemLog < 60_000) return;
		lastMemLog = now;
		Runtime rt = Runtime.getRuntime();
		var wk = FarView.workers();
		FarView.LOG.info("Vantage memory: heap {}/{} MB, nodes {}, LOD data {} MB, unuploaded meshes {} MB, upload queue {}, "
				+ "GPU arena {}/{} MB (cap {} MB), unsaved {}, worker queue {}; last 60 s: GPU evictions {}, dropped (GPU full) {}, "
				+ "RAM drops far/cap {}/{}, heap pauses {} (heap tight now: {}), drawn quads {}k of {}k budget",
			(rt.totalMemory() - rt.freeMemory()) >> 20, rt.maxMemory() >> 20, world.nodeCount(), world.dataBytes >> 20,
			Mesh.LIVE_BYTES.get() >> 20, uploadQueue.size(), arena.used() >> 20, arena.size() >> 20,
			maxGpuBytes(FarView.config()) >> 20, world.storagePending(), wk == null ? 0 : wk.queued(),
			statEvicted, statDroppedFull, world.droppedFar.getAndSet(0), world.droppedCap.getAndSet(0),
			world.heapPauses.getAndSet(0), LodWorld.heapTight(), statQuads / 1000, FarView.config().rQuadBudget / 1000);
		FarView.LOG.info("Vantage timing (last 60 s): {}", timing());
		statEvicted = 0;
		statDroppedFull = 0;
		worstMs = 0;
		slowFrames = 0;
	}

	public void reset() {
		for (LodNode n : new ArrayList<>(onGpu)) {
			freeGpu(n);
			n.gpuVersion = -1;
		}
		onGpu.clear();
		for (LodNode n : uploadQueue) {
			n.inUpload = false;
			Mesh m;
			synchronized (n) {
				m = n.pendingMesh;
				n.pendingMesh = null;
			}
			if (m != null) m.free();
		}
		uploadQueue.clear();
		arena.reset();
		originX = Integer.MIN_VALUE;
		prevOriginId = -1;
		active = false;
		batchCount = 0;
	}

	public void close() {
		reset();
		backend.close();
		MemoryUtil.memFree(uniforms);
		MemoryUtil.memFree(commands);
		MemoryUtil.memFree(padBuf);
	}
}
