package dev.farview.mixin;

import dev.farview.FarView;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.FogRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Move the render-distance fog out to the edge of the LODs so near terrain no longer fades out. */
@Mixin(FogRenderer.class)
public abstract class FogRendererMixin {
	@Inject(method = "setupFog", at = @At("RETURN"))
	private void farview$extendFog(CallbackInfoReturnable<FogData> cir) {
		float end = FarView.fogEndBlocks();
		if (end <= 0) return;
		FogData fog = cir.getReturnValue();
		float vanillaEnd = fog.renderDistanceEnd;
		if (end > vanillaEnd) {
			float span = Math.max(64.0F, end * 0.18F);
			fog.renderDistanceStart = end - span;
			fog.renderDistanceEnd = end;
			// Atmospheric sky fog is clamped to the vanilla render distance; let it reach the LOD horizon.
			if (fog.skyEnd >= vanillaEnd - 0.5F) fog.skyEnd = end;
		}
	}
}
