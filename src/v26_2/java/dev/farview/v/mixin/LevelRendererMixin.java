package dev.farview.v.mixin;

import dev.farview.FarView;
import net.minecraft.client.renderer.LevelRenderer;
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
}
