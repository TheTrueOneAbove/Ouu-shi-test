package dev.farview.v;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.device.GpuSurface;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.farview.FarView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Optional;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Frame generation: after each real frame is presented, presents one extra frame made by turning the last world image
 * to where the camera is predicted to point half a frame later (rotation-only reprojection). GUI pixels stay put.
 */
public final class FrameGen {
	private static final BindGroupLayout LAYOUT = BindGroupLayout.builder()
		.withUniform("FrameGen", UniformType.UNIFORM_BUFFER)
		.withUniform("WorldSampler", UniformType.COMBINED_IMAGE_SAMPLER)
		.withUniform("FinalSampler", UniformType.COMBINED_IMAGE_SAMPLER)
		.build();

	private static final RenderPipeline PIPELINE = RenderPipeline.builder()
		.withLocation(Identifier.fromNamespaceAndPath(FarView.MOD_ID, "pipeline/framegen"))
		.withVertexShader(Identifier.withDefaultNamespace("core/screenquad"))
		.withFragmentShader(Identifier.fromNamespaceAndPath(FarView.MOD_ID, "core/framegen"))
		.withBindGroupLayout(LAYOUT)
		.withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
		.withColorTargetState(ColorTargetState.DEFAULT)
		.build();

	private static GpuTexture world, out;
	private static GpuTextureView worldView, outView;
	private static GpuBuffer uniforms;
	private static int w, h;
	private static boolean captured, broken;
	private static float yaw, pitch, lastYaw, lastPitch, tanX, tanY;
	private static final ByteBuffer DATA = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder());

	private FrameGen() {}

	/** Called right before the GUI is drawn: keeps the world image and the camera it was seen from. */
	public static void captureWorld() {
		captured = false;
		Minecraft mc = Minecraft.getInstance();
		if (broken || !FarView.config().frameGeneration || mc.level == null || mc.gui.screen() != null) return;
		try {
			RenderTarget main = mc.gameRenderer.mainRenderTarget();
			GpuTexture src = main.getColorTexture();
			if (src == null) return;
			ensure(main.width, main.height, src);
			RenderSystem.getDevice().createCommandEncoder().copyTextureToTexture(src, world, 0, 0, 0, 0, 0, w, h);
			Camera cam = mc.gameRenderer.mainCamera();
			lastYaw = yaw;
			lastPitch = pitch;
			yaw = cam.yRot();
			pitch = cam.xRot();
			tanY = (float) Math.tan(Math.toRadians(cam.getFov()) * 0.5);
			tanX = tanY * w / Math.max(1, h);
			captured = true;
		} catch (Throwable t) {
			fail(t);
		}
	}

	/** Called right after the real frame was presented. */
	public static void presentExtra(GpuSurface surface) {
		if (!captured) return;
		captured = false;
		float dYaw = Mth.wrapDegrees(yaw - lastYaw) * 0.5f, dPitch = (pitch - lastPitch) * 0.5f;
		if (Math.abs(dYaw) > 30 || Math.abs(dPitch) > 30) return; // teleport or respawn, not a turn
		try {
			if (!surface.isAcquired()) surface.acquireNextTexture();
			if (!surface.isAcquired()) return;
			// Old view <- new view: a ray seen in the predicted view, expressed in the captured view.
			Matrix3f r = new Matrix3f().set(look(yaw, pitch).conjugate().mul(look(yaw + dYaw, Mth.clamp(pitch + dPitch, -90, 90))));
			Vector3f row = new Vector3f();
			DATA.clear();
			for (int i = 0; i < 3; i++) {
				r.getRow(i, row);
				DATA.putFloat(row.x).putFloat(row.y).putFloat(row.z).putFloat(0);
			}
			DATA.putFloat(tanX).putFloat(tanY).putFloat(0).putFloat(0).flip();
			GpuDevice device = RenderSystem.getDevice();
			CommandEncoder enc = device.createCommandEncoder();
			enc.writeToBuffer(uniforms.slice(0, 64), DATA);
			var sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
			try (RenderPass pass = enc.createRenderPass(() -> "FarView frame generation", outView, Optional.empty())) {
				pass.setPipeline(RenderSystem.getCompiledPipeline(PIPELINE));
				pass.setUniform("FrameGen", uniforms.slice(0, 64));
				pass.setUniform("WorldSampler", worldView, sampler);
				pass.setUniform("FinalSampler", Minecraft.getInstance().gameRenderer.mainRenderTarget().getColorTextureView(), sampler);
				pass.draw(3, 1, 0, 0);
			}
			surface.blitFromTexture(device.createCommandEncoder(), outView);
			device.createCommandEncoder().submit();
			surface.present();
		} catch (Throwable t) {
			fail(t);
		}
	}

	/** World-from-view rotation of a camera, as vanilla's Camera builds it. */
	static Quaternionf look(float yawDeg, float pitchDeg) {
		return new Quaternionf().rotationYXZ((float) Math.PI - yawDeg * Mth.DEG_TO_RAD, -pitchDeg * Mth.DEG_TO_RAD, 0);
	}

	private static void ensure(int width, int height, GpuTexture like) {
		if (world != null && width == w && height == h) return;
		close();
		GpuDevice device = RenderSystem.getDevice();
		w = width;
		h = height;
		world = device.createTexture(() -> "FarView framegen world", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
			like.getFormat(), w, h, 1, 1);
		out = device.createTexture(() -> "FarView framegen out",
			GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_SRC, like.getFormat(), w, h, 1, 1);
		worldView = device.createTextureView(world);
		outView = device.createTextureView(out);
		if (uniforms == null) uniforms = device.createBuffer(() -> "FarView framegen", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, 64);
	}

	private static void fail(Throwable t) {
		broken = true;
		captured = false;
		FarView.LOG.warn("Frame generation turned off after an error", t);
	}

	private static void close() {
		if (worldView != null) worldView.close();
		if (outView != null) outView.close();
		if (world != null) world.close();
		if (out != null) out.close();
		world = out = null;
		worldView = outView = null;
	}
}
