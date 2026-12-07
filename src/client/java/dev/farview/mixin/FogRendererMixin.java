package dev.farview.mixin;

import dev.farview.FarView;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.world.level.material.FogType;
import net.minecraft.client.renderer.fog.FogRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Move the render-distance fog out to the edge of the LODs so near terrain no longer fades out. */
// Priority below the default so this runs before other mods (e.g. Sodium) read the fog at the same point.
@Mixin(value = FogRenderer.class, priority = 900)
public abstract class FogRendererMixin {
	@Inject(method = "setupFog", at = @At("RETURN"))
	private void farview$extendFog(Camera camera, int renderDistanceInChunks, DeltaTracker deltaTracker, float darken,
								   ClientLevel level, CallbackInfoReturnable<FogData> cir) {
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
			// Open-air haze ends at ~1024 blocks by default, which would hide distant LODs entirely. Stretch it
			// in proportion to the LOD distance; thick fogs (water, lava, blindness, nether) stay untouched.
			if (camera.getFluidInCamera() == FogType.NONE && fog.environmentalEnd > 160.0F && end > 1024.0F) {
				float k = end / 1024.0F;
				fog.environmentalStart *= k;
				fog.environmentalEnd *= k;
			}
		}
	}
}
