package dev.farview.v.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.farview.FarView;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
	/** Selection, uploads and uniform writes must happen before the main render pass opens. */
	@Inject(method = "render", at = @At("HEAD"))
	private void farview$beforeRender(CallbackInfo ci) {
		FarView.beforeLevelRender();
	}

	/**
	 * Draw LODs right after opaque terrain, inside the game's main pass. Wrapping the call (rather than
	 * hooking ChunkSectionsToRender itself) keeps working when a mod such as Sodium substitutes its own
	 * terrain renderer through a subclass.
	 */
	@WrapOperation(method = "executeSolid", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;renderGroup(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;Lcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/renderpearl/api/textures/GpuSampler;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Z)V"))
	private void farview$drawLods(ChunkSectionsToRender chunks, ChunkSectionLayerGroup group, RenderPass pass,
								  GpuSampler sampler, GpuTextureView atlas, boolean wireframe, Operation<Void> original) {
		original.call(chunks, group, pass, sampler, atlas, wireframe);
		if (group == ChunkSectionLayerGroup.OPAQUE) FarView.drawInPass(pass);
	}

	/**
	 * See-through LOD water goes in the translucent terrain phase, right before the real translucent
	 * terrain (so real water blends over it). Shader packs need this: their water program only exists in
	 * that phase.
	 */
	@WrapOperation(method = "executeClassicTransparency", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;renderGroup(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;Lcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/renderpearl/api/textures/GpuSampler;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Z)V"))
	private void farview$drawLodWater(ChunkSectionsToRender chunks, ChunkSectionLayerGroup group, RenderPass pass,
									  GpuSampler sampler, GpuTextureView atlas, boolean wireframe, Operation<Void> original) {
		if (group == ChunkSectionLayerGroup.TRANSLUCENT) FarView.drawWaterInPass(pass);
		original.call(chunks, group, pass, sampler, atlas, wireframe);
	}
}
