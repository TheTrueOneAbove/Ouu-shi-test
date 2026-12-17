package dev.farview.v.mixin;

import com.mojang.renderpearl.api.device.GpuSurface;
import dev.farview.v.FrameGen;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
	@Shadow @Final private GpuSurface windowSurface;

	@Inject(method = "renderFrame", at = @At(value = "INVOKE",
		target = "Lcom/mojang/renderpearl/api/device/GpuSurface;present()V", shift = At.Shift.AFTER))
	private void farview$extraFrame(boolean advanceGameTime, CallbackInfo ci) {
		FrameGen.presentExtra(windowSurface);
	}
}
