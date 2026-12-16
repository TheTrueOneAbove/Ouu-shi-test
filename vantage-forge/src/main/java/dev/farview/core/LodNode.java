package dev.farview.core;

import dev.farview.mesh.Mesh;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** One LOD node: its column data plus loading, meshing and GPU state. */
public final class LodNode {
	public static final int NONE = 0, LOADING = 1, READY = 2;

	public final long key;
	public final int level, x, z;

	/** Current column data; null until loaded from disk or first written. Replaced copy-on-write. */
	public volatile NodeData data;
	public final AtomicInteger state = new AtomicInteger(NONE);
	public final AtomicInteger version = new AtomicInteger();
	public final AtomicBoolean meshQueued = new AtomicBoolean();
	public volatile boolean dirty;
	public volatile boolean removed;
	/** Mesh waiting to be uploaded by the render thread. */
	public volatile Mesh pendingMesh;
	public volatile long lastTouched;
	/** Don't mesh again before this time (its last upload found the GPU budget full). */
	public volatile long retryAfter;

	// ---- Render-thread-only state ----
	public long gpuOffset = -1;
	public long gpuBytes;
	public int gpuOrigin;
	public int gpuVersion = -1;
	/** Quad offset/count per face group, relative to gpuOffset. */
	public final int[] faceStart = new int[dev.farview.mesh.LodMesher.GROUPS];
	public final int[] faceCount = new int[dev.farview.mesh.LodMesher.GROUPS];
	public int minY, maxY;
	public boolean meshEmpty;
	public long lastDrawnFrame;
	/** Render thread: split into children last frame (for split/merge hysteresis). */
	public boolean wasSplit;
	/** Render thread: already in the renderer's upload queue. */
	public boolean inUpload;

	public LodNode(long key) {
		this.key = key;
		this.level = NodeKey.level(key);
		this.x = NodeKey.x(key);
		this.z = NodeKey.z(key);
	}

	public int span() { return NodeKey.span(level); }
	public int minBlockX() { return x * span(); }
	public int minBlockZ() { return z * span(); }

	/** True when the node has no mesh usable with the current render origin (render thread). */
	public boolean gpuOriginStale(int originId) {
		return gpuVersion < 0 || (!meshEmpty && gpuOrigin != originId);
	}

	/** Has an uploaded (or known-empty) mesh that the renderer can draw right now. */
	public boolean drawable(int originId) {
		return gpuVersion >= 0 && (meshEmpty || gpuOrigin == originId);
	}
}
