package dev.farview.v.mixin;

import com.mojang.blaze3d.textures.GpuSampler;
import dev.farview.FarView;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChunkSectionsToRender.class)
public abstract class ChunkSectionsToRenderMixin {
	/** Draw LODs right after opaque terrain, onto the same colour and depth targets. */
	@Inject(method = "renderGroup", at = @At("TAIL"))
	private void farview$drawLods(ChunkSectionLayerGroup group, GpuSampler sampler, CallbackInfo ci) {
		if (group == ChunkSectionLayerGroup.OPAQUE) FarView.drawInPass(null);
	}
}
