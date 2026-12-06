package dev.farview.mixin;

import dev.farview.FarView;
import net.minecraft.client.Camera;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Push the far clip plane out to the LOD distance. The game uses reverse-Z depth, so this costs no
 * precision up close.
 */
@Mixin(Camera.class)
public abstract class CameraMixin {
	@Shadow
	private float depthFar;

	@Inject(method = "update", at = @At(value = "FIELD", target = "Lnet/minecraft/client/Camera;depthFar:F", opcode = Opcodes.PUTFIELD, shift = At.Shift.AFTER, ordinal = 0))
	private void farview$extendFar(CallbackInfo ci) {
		float lod = FarView.farPlaneBlocks();
		if (lod > this.depthFar) this.depthFar = lod;
	}
}
