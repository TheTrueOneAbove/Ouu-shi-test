package dev.farview.v.mixin;

import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.farview.FarView;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChunkSectionsToRender.class)
public abstract class ChunkSectionsToRenderMixin {
	/** Draw LODs right after opaque terrain, inside the game's own main pass (same targets, no extra pass). */
	@Inject(method = "renderGroup", at = @At("TAIL"))
	private void farview$drawLods(ChunkSectionLayerGroup group, RenderPass renderPass, GpuSampler sampler,
								  GpuTextureView atlas, boolean wireframe, CallbackInfo ci) {
		if (group == ChunkSectionLayerGroup.OPAQUE) FarView.drawInPass(renderPass);
	}
}
