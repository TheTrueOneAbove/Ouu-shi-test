package dev.farview.v.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.textures.GpuSampler;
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
	 * Draw LODs right after opaque terrain. Wrapping the call (rather than hooking ChunkSectionsToRender
	 * itself) keeps working when a mod such as Sodium substitutes its own terrain renderer.
	 */
	@WrapOperation(method = "lambda$addMainPass$0", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;renderGroup(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;Lcom/mojang/blaze3d/textures/GpuSampler;)V"))
	private void farview$drawLods(ChunkSectionsToRender chunks, ChunkSectionLayerGroup group, GpuSampler sampler,
								  Operation<Void> original) {
		// LOD water goes before the real translucent terrain, so the real water blends over it.
		if (group == ChunkSectionLayerGroup.TRANSLUCENT) FarView.drawWaterInPass(null);
		original.call(chunks, group, sampler);
		if (group == ChunkSectionLayerGroup.OPAQUE) FarView.drawInPass(null);
	}
}
