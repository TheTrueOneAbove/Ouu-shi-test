package dev.farview.render;

import java.nio.ByteBuffer;

/**
 * The thin, game-version-specific part of the renderer. Implementations talk to Mojang's GPU abstraction,
 * which runs on OpenGL or Vulkan depending on the game's graphics backend setting.
 */
public interface RenderBackend {
	/** Bytes reserved per uniform slot (covers std140 size and any offset alignment). */
	int UNIFORM_SLOT = 256;
	/** Bytes of the FarViewFrame block actually used (std140): mat4 + 3 vec4. */
	int UNIFORM_BYTES = 112;
	/** Non-indexed indirect draw command: vertexCount, instanceCount, firstVertex, firstInstance. */
	int COMMAND_BYTES = 16;

	String deviceName();

	String backendName();

	/** One indirect call can draw many nodes (needs multi-draw-indirect and non-zero first instance). */
	boolean supportsIndirect();

	/** Draws can start at a non-zero instance (otherwise the vertex buffer is re-bound per draw). */
	boolean supportsBaseInstance();

	long arenaSize();

	/** Create or grow the geometry buffer, preserving the first {@code keepBytes}. Returns false on failure. */
	boolean resizeArena(long newSize, long keepBytes);

	/** Upload quads; must be called outside a render pass. */
	void upload(long offset, ByteBuffer data);

	/** Copy bytes inside the arena between non-overlapping ranges (GPU side); false when unsupported. */
	default boolean move(long from, long to, long bytes) { return false; }

	/**
	 * Upload this frame's per-batch uniforms and draw commands; called before the main pass starts.
	 * @param uniforms {@code batches * UNIFORM_SLOT} bytes
	 * @param commands {@code count * COMMAND_BYTES} bytes, grouped per batch
	 */
	void prepareFrame(ByteBuffer uniforms, int batches, ByteBuffer commands, int count);

	/**
	 * Record draws. {@code pass} is the game's open render pass when the hook provides one (26.3), or null
	 * when the backend must open its own (26.2).
	 */
	/** Draw phases: everything, only opaque batches, or only see-through water batches. */
	int PHASE_ALL = 0, PHASE_OPAQUE = 1, PHASE_WATER = 2;

	static boolean inPhase(Batch b, int phase) {
		return phase == PHASE_ALL || (b.water == (phase == PHASE_WATER));
	}

	/**
	 * True when see-through water must be drawn in the game's translucent terrain phase (shader packs only
	 * accept water there), instead of right after the opaque LODs.
	 */
	default boolean waterInTranslucentPhase() { return false; }

	/**
	 * Shader-pack shadow pass: draw the opaque LODs into the pack's shadow map. {@code dx, dy, dz} is the offset
	 * from the frame's camera to the shadow pass' camera.
	 */
	default void drawShadow(Batch[] batches, int batchCount, int[] commands, org.joml.Matrix4f modelView,
							org.joml.Matrix4f projection, float dx, float dy, float dz) {}

	/** Replace the block texture lookup table (ARGB texels, row-major), see BlockColors. Render thread. */
	default void uploadSpriteTable(int[] argb, int width, int height) {}

	void draw(Object pass, Batch[] batches, int batchCount, int[] commands, int phase);

	void close();

	// ---- Shader-pack (Iris) mode. Default: the compact instanced path only. ----

	/**
	 * Called at the start of each frame, outside any render pass.
	 * @return true when the geometry format changed (e.g. a shader pack was turned on or off) and every
	 *         uploaded mesh must be rebuilt
	 */
	default boolean beginFrame() { return false; }

	/** Bytes one quad takes in GPU memory: 16 for the instanced path. */
	default int quadBytes() { return 16; }

	/**
	 * True when draws address one node at a time: command word 0 is the node's byte offset divided by
	 * {@link Arena#ALIGN}, and word 3 the first quad inside that node.
	 */
	default boolean perNodeDraws() { return false; }

	/** Convert a packed 16-byte-per-quad mesh into this backend's GPU format (identity by default). */
	default ByteBuffer expand(ByteBuffer quads, int count) { return quads; }

	/** Per-batch transforms for backends that need them; called after {@link #prepareFrame}, outside the pass. */
	default void prepareBatches(Batch[] batches, int batchCount, org.joml.Matrix4f viewRotation, int maxQuadsPerDraw) {}

	/** A run of draw commands sharing one uniform slot and pipeline. */
	final class Batch {
		public int uniformSlot;
		public boolean clip;
		/** Water faces: drawn blended, without depth writes, after every opaque batch. */
		public boolean water;
		/** Batch origin relative to the camera (x, y = -camera y, z). */
		public float ox, oy, oz;
		public int firstCommand;
		public int commandCount;
	}
}
