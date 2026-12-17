/*  This file is part of Vantage, a fork of the Distant Horizons mod (LGPL-3.0). */
package com.seibel.distanthorizons.fabric.mixins.client;

#if MC_VER >= MC_26_3_0
import com.mojang.renderpearl.backend.opengl.GlStateManager;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Vanilla sets glReadBuffer(GL_NONE) on its shared read FBO when copying a depth texture and never restores it,
 * so the next colour copy (screenshots, world icon) fails with GL_INVALID_OPERATION. Restore it before every copy.
 */
@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlCommandEncoder") // package-private
public class MixinGlCommandEncoder
{
	@Shadow @Final private int readFbo;
	
	@Inject(method = "copyTextureToBuffer(Lcom/mojang/renderpearl/api/textures/GpuTexture;Lcom/mojang/renderpearl/api/buffers/GpuBuffer;JLjava/lang/Runnable;IIIII)V", at = @At("HEAD"))
	private void vantage$restoreReadBuffer(CallbackInfo ci)
	{
		GlStateManager._glBindFramebuffer(0x8CA8 /* GL_READ_FRAMEBUFFER */, this.readFbo);
		GlStateManager._glReadBuffer(0x8CE0 /* GL_COLOR_ATTACHMENT0 */);
		GlStateManager._glBindFramebuffer(0x8CA8, 0);
	}
}
#else
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(Entity.class)
public class MixinGlCommandEncoder
{ /* vanilla bug only exists on the 26.3+ renderer */ }
#endif
