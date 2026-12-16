package dev.farview.mesh;

import java.nio.ByteBuffer;
import org.lwjgl.system.MemoryUtil;

/** CPU-side mesh produced by a worker: packed 16-byte quads grouped by face, waiting for GPU upload. */
public final class Mesh {
	public static final int QUAD_BYTES = 16;

	/** Native memory (MemoryUtil); null when the node has no visible faces. */
	public ByteBuffer data;
	public final int[] faceCount = new int[LodMesher.GROUPS];
	public final int quads;
	public final int dataVersion;
	public final int originId;
	public final int minY, maxY;

	/** Native bytes held by all meshes not yet freed (built but not uploaded yet). */
	public static final java.util.concurrent.atomic.AtomicLong LIVE_BYTES = new java.util.concurrent.atomic.AtomicLong();

	public Mesh(ByteBuffer data, int[] faceCount, int quads, int dataVersion, int originId, int minY, int maxY) {
		this.data = data;
		if (data != null) LIVE_BYTES.addAndGet(data.capacity());
		System.arraycopy(faceCount, 0, this.faceCount, 0, LodMesher.GROUPS);
		this.quads = quads;
		this.dataVersion = dataVersion;
		this.originId = originId;
		this.minY = minY;
		this.maxY = maxY;
	}

	public synchronized void free() {
		if (data != null) {
			LIVE_BYTES.addAndGet(-data.capacity());
			MemoryUtil.memFree(data);
			data = null;
		}
	}
}
