package dev.farview.v;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.DeviceFeatures;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import dev.farview.FarView;
import dev.farview.render.RenderBackend;
import java.nio.ByteBuffer;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/** Renderer backend for 26.3 (com.mojang.renderpearl API; runs on OpenGL or Vulkan). */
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
		.build();

	public static final RenderPipeline LOD = pipeline("pipeline/lod", false);
	public static final RenderPipeline LOD_CLIP = pipeline("pipeline/lod_clip", true);

	private static RenderPipeline pipeline(String path, boolean clip) {
		RenderPipeline.Builder b = RenderPipeline.builder()
			.withLocation(Identifier.fromNamespaceAndPath(FarView.MOD_ID, path))
			.withVertexShader(Identifier.fromNamespaceAndPath(FarView.MOD_ID, "core/lod"))
			.withFragmentShader(Identifier.fromNamespaceAndPath(FarView.MOD_ID, "core/lod"))
			.withBindGroupLayout(LAYOUT)
			.withVertexBinding(0, QUAD_FORMAT)
			.withPrimitiveTopology(PrimitiveTopology.TRIANGLE_STRIP)
			.withDepthStencilState(DepthStencilState.DEFAULT)
			.withColorTargetState(ColorTargetState.DEFAULT)
			.withCull(true);
		if (clip) b.withShaderDefine("LOD_CLIP");
		return b.build();
	}

	private final GpuDevice device;
	private final DeviceFeatures features;
	private final int uniformAlign;
	private final int maxIndirect;
	private @Nullable GpuBuffer arena;
	private @Nullable GpuBuffer uniforms;
	private @Nullable GpuBuffer commands;
	private long uniformsSize, commandsSize;
	private final boolean indirect;

	public GpuBackend() {
		device = RenderSystem.getDevice();
		DeviceInfo info = device.getDeviceInfo();
		features = info.features();
		uniformAlign = Math.max(16, info.limits().minUniformOffsetAlignment());
		maxIndirect = Math.max(1, info.limits().maxDrawIndirectDrawCount());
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
	public void upload(long offset, ByteBuffer data) {
		if (arena == null || data == null || !data.hasRemaining()) return;
		device.createCommandEncoder().writeToBuffer(arena.slice(offset, data.remaining()), data.duplicate());
	}

	@Override
	public void prepareFrame(ByteBuffer uniformData, int batches, ByteBuffer commandData, int count) {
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
			slot.position(i * UNIFORM_SLOT).limit(i * UNIFORM_SLOT + 96);
			enc.writeToBuffer(uniforms.slice((long) i * stride, 96), slot);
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
	public void draw(Object passObj, Batch[] batches, int batchCount, int[] cmds) {
		if (arena == null || uniforms == null || !(passObj instanceof RenderPass pass)) return;
		boolean useIndirect = indirect && FarView.config().allowIndirectDraw && commands != null;
		boolean baseInstance = features.nonZeroFirstInstance();
		int stride = slotStride();
		pass.pushDebugGroup(() -> "FarView LODs");
		GpuBufferSlice projection = RenderSystem.getProjectionMatrixBuffer();
		GpuBufferSlice fog = RenderSystem.getShaderFog();
		if (projection != null) pass.setUniform("Projection", projection);
		if (fog != null) pass.setUniform("Fog", fog);
		GpuBufferSlice whole = arena.slice(0, arena.size());
		for (int b = 0; b < batchCount; b++) {
			Batch batch = batches[b];
			pass.setPipeline(RenderSystem.getCompiledPipeline(batch.clip ? LOD_CLIP : LOD));
			pass.setUniform("FarViewFrame", uniforms.slice((long) batch.uniformSlot * stride, 96));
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
		pass.popDebugGroup();
	}

	@Override
	public void close() {
		if (arena != null) arena.close();
		if (uniforms != null) uniforms.close();
		if (commands != null) commands.close();
		arena = uniforms = commands = null;
	}
}
