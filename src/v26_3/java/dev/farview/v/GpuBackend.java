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
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import dev.farview.FarView;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.textures.FilterMode;
import dev.farview.render.Arena;
import dev.farview.render.QuadExpander;
import dev.farview.render.RenderBackend;
import java.nio.ByteBuffer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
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
		.withUniform("Sampler0", UniformType.COMBINED_IMAGE_SAMPLER)
		.withUniform("LodSprites", UniformType.COMBINED_IMAGE_SAMPLER)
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

	// ---- Shader-pack (Iris) mode ----

	/** Vertex layout of Iris' terrain programs (attribute names are what Iris binds by). 52 bytes. */
	private static final VertexFormat IRIS_FORMAT = irisFormat();
	public static final RenderPipeline IRIS_SOLID = irisPipeline("pipeline/lod_shaderpack", false);
	public static final RenderPipeline IRIS_WATER = irisPipeline("pipeline/lod_shaderpack_water", true);
	private static final Identifier WHITE = Identifier.fromNamespaceAndPath(FarView.MOD_ID, "block/lod_white");

	private static VertexFormat irisFormat() {
		VertexFormat f = IrisCompat.present() ? IrisCompat.irisTerrainFormat() : null;
		if (f != null && f.getVertexSize() == QuadExpander.VERTEX_BYTES) return f;
		return VertexFormat.builder(0)
			.addAttribute("Position", GpuFormat.RGB32_FLOAT)
			.addAttribute("Color", GpuFormat.RGBA8_UNORM)
			.addAttribute("UV0", GpuFormat.RG32_FLOAT)
			.addAttribute("UV2", GpuFormat.RG16_SINT)
			.addAttribute("Normal", GpuFormat.RGBA8_SNORM)
			.addAttribute("mc_Entity", GpuFormat.RG16_SINT)
			.addAttribute("mc_midTexCoord", GpuFormat.RG32_FLOAT)
			.addAttribute("at_tangent", GpuFormat.RGBA8_SNORM)
			.addAttribute("at_midBlock", GpuFormat.RGBA8_SNORM)
			.build();
	}

	/**
	 * Shaped like vanilla's block pipeline (same uniforms and samplers), so it is valid on its own and Iris
	 * can swap in the pack's program. A small depth bias pushes LODs behind real terrain where they overlap,
	 * since a pack's shaders cannot do FarView's own clipping.
	 */
	private static RenderPipeline irisPipeline(String path, boolean water) {
		RenderPipeline.Builder b = RenderPipeline.builder()
			.withLocation(Identifier.fromNamespaceAndPath(FarView.MOD_ID, path))
			.withVertexShader(Identifier.withDefaultNamespace("core/block"))
			.withFragmentShader(Identifier.withDefaultNamespace("core/block"))
			.withBindGroupLayout(BindGroupLayouts.GLOBALS)
			.withBindGroupLayout(BindGroupLayouts.FOG)
			.withBindGroupLayout(BindGroupLayouts.SAMPLER0)
			.withBindGroupLayout(BindGroupLayouts.SAMPLER2)
			.withBindGroupLayout(BindGroupLayouts.PROJECTION)
			.withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
			.withVertexBinding(0, IRIS_FORMAT)
			.withPrimitiveTopology(PrimitiveTopology.QUADS);
		if (water) {
			// Like vanilla's translucent terrain: writes depth, because packs compare the water's depth with the
			// opaque depth for refraction, fog under water and reflections.
			b.withDepthStencilState(new DepthStencilState(DepthStencilState.DEFAULT.depthTest(), true, -1.0f, -8.0f))
				.withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
				.withCull(false);
		} else {
			b.withDepthStencilState(new DepthStencilState(DepthStencilState.DEFAULT.depthTest(), true, -1.0f, -8.0f))
				.withColorTargetState(ColorTargetState.DEFAULT)
				.withCull(true);
		}
		return b.build();
	}

	private final QuadExpander expander = new QuadExpander();
	private boolean irisMode;
	private boolean irisUsable = true;
	private GpuBufferSlice[] transforms = new GpuBufferSlice[8];
	private @Nullable GpuBuffer quadIndices;
	private @Nullable IndexType quadIndexType;

	@Override
	public boolean beginFrame() {
		boolean want = irisUsable && IrisCompat.shaderPackInUse();
		if (want && !IrisCompat.assign(IRIS_SOLID, IRIS_WATER)) {
			irisUsable = false;
			want = false;
		}
		if (want) {
			try {
				AbstractTexture t = Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
				if (t instanceof TextureAtlas atlas) {
					TextureAtlasSprite sp = atlas.getSprite(WHITE);
					expander.u = (sp.getU0() + sp.getU1()) * 0.5f;
					expander.v = (sp.getV0() + sp.getV1()) * 0.5f;
				}
			} catch (Throwable ignored) {
				// Keep the previous UV.
			}
			var cfg = FarView.config();
			expander.waterAlpha = cfg.rTransparentWater ? Math.round(cfg.waterAlpha() * 255) : 255;
			expander.table = cfg.rTextureStrength > 0 ? dev.farview.color.BlockColors.spriteTable : null;
			expander.tableW = dev.farview.color.BlockColors.SPRITE_TABLE_W;
			expander.waterTexAlpha = dev.farview.color.BlockColors.waterTextureAlpha;
		}
		boolean idChanged = false;
		if (want) {
			// Pack water shaders (e.g. BSL) get their depth fog from real terrain only and draw LOD water clear, so the
			// expander tints LOD sea floors by depth instead; off, LOD water is plain translucent geometry (Water Opacity).
			int water = FarView.config().packWater ? IrisCompat.blockId(net.minecraft.world.level.block.Blocks.WATER.defaultBlockState()) : -1;
			idChanged = water != expander.waterEntity;
			expander.waterEntity = water;
		}
		boolean changed = want != irisMode || (want && idChanged);
		irisMode = want;
		return changed;
	}

	@Override public int quadBytes() { return irisMode ? QuadExpander.QUAD_BYTES : 16; }
	@Override public boolean perNodeDraws() { return irisMode; }

	@Override
	public ByteBuffer expand(ByteBuffer quads, int count) {
		return irisMode ? expander.expand(quads, count) : quads;
	}

	@Override
	public void prepareBatches(Batch[] batches, int batchCount, Matrix4f view, int maxQuads) {
		if (!irisMode) return;
		if (transforms.length < batchCount) transforms = new GpuBufferSlice[batchCount];
		for (int i = 0; i < batchCount; i++) {
			Batch b = batches[i];
			transforms[i] = RenderSystem.getDynamicUniforms().writeTransform(new Matrix4f(view), new Vector4f(1, 1, 1, 1),
				new Vector3f(b.ox, b.oy, b.oz), new Matrix4f());
		}
		// Index buffer for "quads" topology, sized here because it may need a write (not allowed in the pass).
		RenderSystem.AutoStorageIndexBuffer auto = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
		quadIndices = auto.getBuffer(Math.max(6, maxQuads * 6));
		quadIndexType = auto.type();
	}

	private void drawShaderPack(RenderPass pass, Batch[] batches, int batchCount, int[] cmds, int phase) {
		if (quadIndices == null || quadIndexType == null) return;
		Minecraft mc = Minecraft.getInstance();
		pass.pushDebugGroup(() -> "FarView LODs (shader pack)");
		try {
			RenderSystem.bindDefaultUniforms(pass);
			pass.setUniform("Sampler0", mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).getTextureView(),
				RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
			pass.setUniform("Sampler2", mc.gameRenderer.lightmap(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
			for (int b = 0; b < batchCount; b++) {
				Batch batch = batches[b];
				if (transforms[b] == null || !RenderBackend.inPhase(batch, phase)) continue;
				pass.setPipeline(RenderSystem.getCompiledPipeline(batch.water ? IRIS_WATER : IRIS_SOLID));
				pass.setUniform("DynamicTransforms", transforms[b]);
				pass.setIndexBuffer(quadIndices, quadIndexType);
				for (int c = batch.firstCommand, e = c + batch.commandCount; c < e; c++) {
					long node = (long) cmds[c * 4] * Arena.ALIGN;
					int n = cmds[c * 4 + 1];
					long first = node + (long) cmds[c * 4 + 3] * QuadExpander.QUAD_BYTES;
					pass.setVertexBuffer(0, arena.slice(first, (long) n * QuadExpander.QUAD_BYTES));
					pass.drawIndexed(n * 6, 1, 0, 0, 0);
				}
			}
		} finally {
			pass.popDebugGroup();
		}
	}

	@Override
	public boolean waterInTranslucentPhase() {
		// Shader packs only have a water program in the translucent phase. Vanilla's classic transparency
		// draws translucent terrain in the same pass, after the opaque terrain; with improved transparency
		// (order-independent) there is no such call, so water stays with the opaque LODs.
		return irisMode || !Minecraft.getInstance().gameRenderer.useImprovedTransparency();
	}

	private net.minecraft.client.renderer.@Nullable ProjectionMatrixBuffer shadowProjection;

	@Override
	public void drawShadow(Batch[] batches, int batchCount, int[] cmds, Matrix4f modelView, Matrix4f projection,
						   float dx, float dy, float dz) {
		if (!irisMode || arena == null || quadIndices == null || quadIndexType == null) return;
		// Real chunks cast their own shadows: only LODs outside them go in the shadow map (no z-fighting between
		// the two, and less to draw). Water does not cast shadows.
		GpuBufferSlice[] tf = new GpuBufferSlice[batchCount];
		boolean any = false;
		for (int i = 0; i < batchCount; i++) {
			Batch b = batches[i];
			if (b.water || b.clip) continue;
			tf[i] = RenderSystem.getDynamicUniforms().writeTransform(new Matrix4f(modelView), new Vector4f(1, 1, 1, 1),
				new Vector3f(b.ox + dx, b.oy + dy, b.oz + dz), new Matrix4f());
			any = true;
		}
		if (!any) return;
		if (shadowProjection == null) shadowProjection = new net.minecraft.client.renderer.ProjectionMatrixBuffer("farview shadow");
		GpuBufferSlice proj = shadowProjection.getBuffer(projection);
		Minecraft mc = Minecraft.getInstance();
		var target = mc.gameRenderer.mainRenderTarget();
		try (RenderPass pass = device.createCommandEncoder().createRenderPass(() -> "FarView LOD shadows",
				target.getColorTextureView(), java.util.Optional.empty(), target.getDepthTextureView(), java.util.OptionalDouble.empty())) {
			pass.pushDebugGroup(() -> "FarView LOD shadows");
			try {
				RenderSystem.bindDefaultUniforms(pass);
				pass.setUniform("Projection", proj);
				pass.setUniform("Sampler0", mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).getTextureView(),
					RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
				pass.setUniform("Sampler2", mc.gameRenderer.lightmap(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
				pass.setPipeline(RenderSystem.getCompiledPipeline(IRIS_SOLID));
				pass.setIndexBuffer(quadIndices, quadIndexType);
				for (int b = 0; b < batchCount; b++) {
					if (tf[b] == null) continue;
					Batch batch = batches[b];
					pass.setUniform("DynamicTransforms", tf[b]);
					for (int c = batch.firstCommand, e = c + batch.commandCount; c < e; c++) {
						long node = (long) cmds[c * 4] * Arena.ALIGN;
						int n = cmds[c * 4 + 1];
						long first = node + (long) cmds[c * 4 + 3] * QuadExpander.QUAD_BYTES;
						pass.setVertexBuffer(0, arena.slice(first, (long) n * QuadExpander.QUAD_BYTES));
						pass.drawIndexed(n * 6, 1, 0, 0, 0);
					}
				}
			} finally {
				pass.popDebugGroup();
			}
		}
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
		if (indirect && !irisMode && FarView.config().allowIndirectDraw && count > 0) {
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
	public void draw(Object passObj, Batch[] batches, int batchCount, int[] cmds, int phase) {
		if (arena == null || uniforms == null || !(passObj instanceof RenderPass pass)) return;
		if (irisMode) {
			drawShaderPack(pass, batches, batchCount, cmds, phase);
			return;
		}
		boolean useIndirect = indirect && FarView.config().allowIndirectDraw && commands != null;
		boolean baseInstance = features.nonZeroFirstInstance();
		int stride = slotStride();
		pass.pushDebugGroup(() -> "FarView LODs");
		try {
			GpuBufferSlice projection = RenderSystem.getProjectionMatrixBuffer();
			GpuBufferSlice fog = RenderSystem.getShaderFog();
			if (projection != null) pass.setUniform("Projection", projection);
			if (fog != null) pass.setUniform("Fog", fog);
			bindTextures(pass);
			GpuBufferSlice whole = arena.slice(0, arena.size());
			for (int b = 0; b < batchCount; b++) {
				Batch batch = batches[b];
				if (!RenderBackend.inPhase(batch, phase)) continue;
				pass.setPipeline(RenderSystem.getCompiledPipeline(pipelineFor(batch)));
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
		} finally {
			pass.popDebugGroup();
		}
	}

	private com.mojang.renderpearl.api.textures.@Nullable GpuTexture spriteTex;
	private com.mojang.renderpearl.api.textures.@Nullable GpuTextureView spriteView;

	@Override
	public void uploadSpriteTable(int[] argb, int width, int height) {
		if (spriteTex == null) {
			spriteTex = device.createTexture(() -> "FarView block textures",
				com.mojang.renderpearl.api.textures.GpuTexture.USAGE_TEXTURE_BINDING | com.mojang.renderpearl.api.textures.GpuTexture.USAGE_COPY_DST,
				GpuFormat.RGBA8_UNORM, width, height, 1, 1);
			spriteView = device.createTextureView(spriteTex);
		}
		try (com.mojang.blaze3d.platform.NativeImage img = new com.mojang.blaze3d.platform.NativeImage(width, height, false)) {
			for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) img.setPixel(x, y, argb[y * width + x]);
			device.createCommandEncoder().writeToTexture(spriteTex, img);
		}
	}

	private void bindTextures(RenderPass pass) {
		var atlas = Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).getTextureView();
		pass.setUniform("Sampler0", atlas, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST, true));
		var sprites = spriteView != null ? spriteView : atlas;
		pass.setUniform("LodSprites", sprites, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
	}

	@Override
	public void close() {
		if (shadowProjection != null) shadowProjection.close();
		shadowProjection = null;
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
		expander.close();
	}
}
