package dev.farview.v;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.DeviceFeatures;
import com.mojang.blaze3d.systems.DeviceInfo;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.pipeline.BindGroupLayout;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.farview.FarView;
import dev.farview.render.RenderBackend;
import com.mojang.blaze3d.pipeline.RenderTarget;
import java.nio.ByteBuffer;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/** Renderer backend for 26.2 (com.mojang.blaze3d API; runs on OpenGL or Vulkan). */
public final class GpuBackend implements RenderBackend {
	/** One instance per quad: 16 bytes. */
	public static final VertexFormat QUAD_FORMAT = VertexFormat.builder(1)
		.addAttribute("QuadPos", GpuFormat.RGBA16_SINT)
		.addAttribute("QuadSize", GpuFormat.RG16_UINT)
		.addAttribute("QuadColor", GpuFormat.RGBA8_UNORM)
		.build();

	private static final BindGroupLayout LAYOUT = BindGroupLayout.builder()
		.withUniform("Projection", UniformType.UNIFORM_BUFFER)
		.withUniform("Fog", UniformType.UNIFORM_BUFFER)
		.withUniform("FarViewFrame", UniformType.UNIFORM_BUFFER)
		.withSampler("Sampler0")
		.withSampler("LodSprites")
		.build();

	public static final RenderPipeline LOD = pipeline("pipeline/lod", false, false);
	public static final RenderPipeline LOD_CLIP = pipeline("pipeline/lod_clip", true, false);
	public static final RenderPipeline WATER = pipeline("pipeline/lod_water", false, true);
	public static final RenderPipeline WATER_CLIP = pipeline("pipeline/lod_water_clip", true, true);

	private static RenderPipeline pipeline(String path, boolean clip, boolean water) {
		RenderPipeline.Builder b = RenderPipeline.builder()
			.withLocation(Identifier.fromNamespaceAndPath(FarView.MOD_ID, path))
			.withVertexShader(Identifier.fromNamespaceAndPath(FarView.MOD_ID, "core/lod"))
			.withFragmentShader(Identifier.fromNamespaceAndPath(FarView.MOD_ID, "core/lod"))
			.withBindGroupLayout(LAYOUT)
			.withVertexBinding(0, QUAD_FORMAT)
			.withPrimitiveTopology(PrimitiveTopology.TRIANGLE_STRIP);
		if (water) {
			// See-through: blended, depth-tested but not written, visible from both sides.
			b.withDepthStencilState(new DepthStencilState(DepthStencilState.DEFAULT.depthTest(), false))
				.withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
				.withCull(false)
				.withShaderDefine("LOD_WATER");
		} else {
			b.withDepthStencilState(DepthStencilState.DEFAULT)
				.withColorTargetState(ColorTargetState.DEFAULT)
				.withCull(true);
		}
		if (clip) b.withShaderDefine("LOD_CLIP");
		return b.build();
	}

	static RenderPipeline pipelineFor(Batch batch) {
		return batch.water ? (batch.clip ? WATER_CLIP : WATER) : (batch.clip ? LOD_CLIP : LOD);
	}

	private final GpuDevice device;
	private final DeviceFeatures features;
	private final int uniformAlign;
	private final int maxIndirect;
	private @Nullable GpuBuffer arena;
	private @Nullable GpuBuffer uniforms;
	private @Nullable GpuBuffer commands;
	private long uniformsSize, commandsSize;
	// Per-frame buffers are rotated through a small ring so a frame never rewrites a buffer the GPU may still be reading
	// (which stalls the driver and shows up as stutter under vsync).
	private static final int RING = 3;
	private final GpuBuffer[] uRing = new GpuBuffer[RING], cRing = new GpuBuffer[RING];
	private final long[] uRingSize = new long[RING], cRingSize = new long[RING];
	private int ring;

	private void rotateRing() {
		uRing[ring] = uniforms; uRingSize[ring] = uniformsSize;
		cRing[ring] = commands; cRingSize[ring] = commandsSize;
		ring = (ring + 1) % RING;
		uniforms = uRing[ring]; uniformsSize = uRingSize[ring];
		commands = cRing[ring]; commandsSize = cRingSize[ring];
	}
	private final boolean indirect;

	public GpuBackend() {
		device = RenderSystem.getDevice();
		DeviceInfo info = device.getDeviceInfo();
		features = info.features();
		uniformAlign = Math.max(16, info.limits().minUniformOffsetAlignment());
		maxIndirect = 1 << 16;
		indirect = features.drawIndirect() && features.multiDrawIndirect() && features.nonZeroFirstInstance();
	}

	@Override public String deviceName() { return device.getDeviceInfo().name(); }
	@Override public String backendName() { return device.getDeviceInfo().backendName(); }
	@Override public boolean supportsIndirect() { return indirect; }
	@Override public boolean supportsBaseInstance() { return features.nonZeroFirstInstance(); }
	@Override public long arenaSize() { return arena == null ? 0 : arena.size(); }

	private int slotStride() {
		return Math.max(UNIFORM_SLOT, (UNIFORM_SLOT + uniformAlign - 1) / uniformAlign * uniformAlign);
	}

	@Override
	public boolean resizeArena(long newSize, long keepBytes) {
		try {
			GpuBuffer fresh = device.createBuffer(() -> "FarView LOD geometry",
				GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_COPY_SRC, newSize);
			if (arena != null) {
				if (keepBytes > 0) {
					device.createCommandEncoder().copyToBuffer(arena.slice(0, Math.min(keepBytes, arena.size())),
						fresh.slice(0, Math.min(keepBytes, arena.size())));
				}
				arena.close();
			}
			arena = fresh;
			return true;
		} catch (Throwable t) {
			FarView.LOG.warn("Could not allocate {} MB of LOD geometry memory", newSize >> 20, t);
			return false;
		}
	}

	@Override
	public boolean move(long from, long to, long bytes) {
		if (arena == null) return false;
		device.createCommandEncoder().copyToBuffer(arena.slice(from, bytes), arena.slice(to, bytes));
		return true;
	}

	@Override
	public void upload(long offset, ByteBuffer data) {
		if (arena == null || data == null || !data.hasRemaining()) return;
		device.createCommandEncoder().writeToBuffer(arena.slice(offset, data.remaining()), data.duplicate());
	}

	@Override
	public void prepareFrame(ByteBuffer uniformData, int batches, ByteBuffer commandData, int count) {
		rotateRing();
		CommandEncoder enc = device.createCommandEncoder();
		int stride = slotStride();
		long needU = (long) batches * stride;
		if (uniforms == null || uniformsSize < needU) {
			if (uniforms != null) uniforms.close();
			uniformsSize = Math.max(needU, 4L * stride);
			uniforms = device.createBuffer(() -> "FarView frame uniforms",
				GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, uniformsSize);
		}
		for (int i = 0; i < batches; i++) {
			ByteBuffer slot = uniformData.duplicate();
			slot.position(i * UNIFORM_SLOT).limit(i * UNIFORM_SLOT + UNIFORM_BYTES);
			enc.writeToBuffer(uniforms.slice((long) i * stride, UNIFORM_BYTES), slot);
		}
		if (indirect && FarView.config().allowIndirectDraw && count > 0) {
			long needC = (long) count * COMMAND_BYTES;
			if (commands == null || commandsSize < needC) {
				if (commands != null) commands.close();
				commandsSize = Math.max(needC * 3 / 2, 64 * 1024);
				commands = device.createBuffer(() -> "FarView draw commands",
					GpuBuffer.USAGE_INDIRECT_PARAMETERS | GpuBuffer.USAGE_COPY_DST, commandsSize);
			}
			enc.writeToBuffer(commands.slice(0, needC), commandData.duplicate());
		}
	}

	@Override
	public void draw(Object ignored, Batch[] batches, int batchCount, int[] cmds, int phase) {
		if (arena == null || uniforms == null) return;
		boolean any = false;
		for (int b = 0; b < batchCount && !any; b++) any = RenderBackend.inPhase(batches[b], phase);
		if (!any) return;
		// 26.2 opens and closes a pass per terrain group, so LODs get their own pass on the same target,
		// keeping the depth written by terrain (no clears). Water goes to the translucent group's target
		// (a separate one with Fabulous graphics), right before vanilla's translucent terrain.
		RenderTarget target = (phase == PHASE_WATER ? ChunkSectionLayerGroup.TRANSLUCENT : ChunkSectionLayerGroup.OPAQUE).outputTarget();
		if (target == null || target.getColorTextureView() == null) return;
		try (RenderPass pass = device.createCommandEncoder().createRenderPass(() -> "FarView LODs",
				target.getColorTextureView(), Optional.empty(), target.getDepthTextureView(), OptionalDouble.empty())) {
			record(pass, batches, batchCount, cmds, phase);
		}
	}

	@Override
	public boolean waterInTranslucentPhase() {
		return true;
	}

	private void record(RenderPass pass, Batch[] batches, int batchCount, int[] cmds, int phase) {
		boolean useIndirect = indirect && FarView.config().allowIndirectDraw && commands != null;
		boolean baseInstance = features.nonZeroFirstInstance();
		int stride = slotStride();
		GpuBufferSlice projection = RenderSystem.getProjectionMatrixBuffer();
		GpuBufferSlice fog = RenderSystem.getShaderFog();
		if (projection != null) pass.setUniform("Projection", projection);
		if (fog != null) pass.setUniform("Fog", fog);
		bindTextures(pass);
		GpuBufferSlice whole = arena.slice(0, arena.size());
		for (int b = 0; b < batchCount; b++) {
			Batch batch = batches[b];
			if (!RenderBackend.inPhase(batch, phase)) continue;
			pass.setPipeline(pipelineFor(batch));
			pass.setUniform("FarViewFrame", uniforms.slice((long) batch.uniformSlot * stride, UNIFORM_BYTES));
			if (useIndirect) {
				pass.setVertexBuffer(0, whole);
				int done = 0;
				while (done < batch.commandCount) {
					int n = Math.min(batch.commandCount - done, maxIndirect);
					pass.drawIndirect(commands.slice((long) (batch.firstCommand + done) * COMMAND_BYTES, (long) n * COMMAND_BYTES), n);
					done += n;
				}
			} else if (baseInstance) {
				pass.setVertexBuffer(0, whole);
				for (int c = batch.firstCommand, e = c + batch.commandCount; c < e; c++) {
					pass.draw(4, cmds[c * 4 + 1], 0, cmds[c * 4 + 3]);
				}
			} else {
				for (int c = batch.firstCommand, e = c + batch.commandCount; c < e; c++) {
					long first = (long) cmds[c * 4 + 3] * 16L;
					int n = cmds[c * 4 + 1];
					pass.setVertexBuffer(0, arena.slice(first, (long) n * 16L));
					pass.draw(4, n, 0, 0);
				}
			}
		}
	}

	private com.mojang.blaze3d.textures.@Nullable GpuTexture spriteTex;
	private com.mojang.blaze3d.textures.@Nullable GpuTextureView spriteView;

	@Override
	public void uploadSpriteTable(int[] argb, int width, int height) {
		if (spriteTex == null) {
			spriteTex = device.createTexture(() -> "FarView block textures",
				com.mojang.blaze3d.textures.GpuTexture.USAGE_TEXTURE_BINDING | com.mojang.blaze3d.textures.GpuTexture.USAGE_COPY_DST,
				GpuFormat.RGBA8_UNORM, width, height, 1, 1);
			spriteView = device.createTextureView(spriteTex);
		}
		try (com.mojang.blaze3d.platform.NativeImage img = new com.mojang.blaze3d.platform.NativeImage(width, height, false)) {
			for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) img.setPixel(x, y, argb[y * width + x]);
			device.createCommandEncoder().writeToTexture(spriteTex, img);
		}
	}

	private void bindTextures(RenderPass pass) {
		var atlas = net.minecraft.client.Minecraft.getInstance().getTextureManager()
			.getTexture(net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS).getTextureView();
		pass.bindTexture("Sampler0", atlas, RenderSystem.getSamplerCache().getClampToEdge(com.mojang.blaze3d.textures.FilterMode.NEAREST, true));
		var sprites = spriteView != null ? spriteView : atlas;
		pass.bindTexture("LodSprites", sprites, RenderSystem.getSamplerCache().getClampToEdge(com.mojang.blaze3d.textures.FilterMode.NEAREST));
	}

	@Override
	public void close() {
		if (spriteTex != null) spriteTex.close();
		spriteTex = null;
		spriteView = null;
		if (arena != null) arena.close();
		rotateRing();
		for (int i = 0; i < RING; i++) {
			if (uRing[i] != null) uRing[i].close();
			if (cRing[i] != null) cRing[i].close();
			uRing[i] = cRing[i] = null;
		}
		uniforms = commands = null;
		arena = null;
	}
}
