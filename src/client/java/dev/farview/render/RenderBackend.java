package dev.farview.render;

import java.nio.ByteBuffer;

/**
 * The thin, game-version-specific part of the renderer. Implementations talk to Mojang's GPU abstraction,
 * which runs on OpenGL or Vulkan depending on the game's graphics backend setting.
 */
public interface RenderBackend {
	/** Bytes reserved per uniform slot (covers std140 size and any offset alignment). */
	int UNIFORM_SLOT = 256;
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
	void draw(Object pass, Batch[] batches, int batchCount, int[] commands);

	void close();

	/** A run of draw commands sharing one uniform slot and pipeline. */
	final class Batch {
		public int uniformSlot;
		public boolean clip;
		public int firstCommand;
		public int commandCount;
	}
}
