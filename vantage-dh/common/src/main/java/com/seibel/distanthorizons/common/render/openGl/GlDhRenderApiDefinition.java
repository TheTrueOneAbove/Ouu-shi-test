package com.seibel.distanthorizons.common.render.openGl;

import com.seibel.distanthorizons.api.enums.config.EDhApiDepthDirection;
import com.seibel.distanthorizons.api.enums.config.EDhApiRenderingApi;
import com.seibel.distanthorizons.api.enums.config.EDhApiDepthRange;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainVertexFormat;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.*;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiVertexBufferWrapper;
import com.seibel.distanthorizons.common.render.openGl.generic.GlGenericObjectRenderer;
import com.seibel.distanthorizons.common.render.openGl.generic.GlGenericObjectVertexContainer;
import com.seibel.distanthorizons.common.render.openGl.glObject.GlDummyUniformData;
import com.seibel.distanthorizons.common.render.openGl.glObject.buffer.GLVertexBuffer;
import com.seibel.distanthorizons.common.render.openGl.postProcessing.antialiasing.GlDhTaaRenderer;
import com.seibel.distanthorizons.common.render.openGl.postProcessing.fade.GlDhFarFadeRenderer;
import com.seibel.distanthorizons.common.render.openGl.postProcessing.fade.GlVanillaFadeRenderer;
import com.seibel.distanthorizons.common.render.openGl.postProcessing.fog.GlDhFogRenderer;
import com.seibel.distanthorizons.common.render.openGl.postProcessing.ssao.GlDhSSAORenderer;
import com.seibel.distanthorizons.common.render.openGl.terrain.GlBlockTextureAtlas;
import com.seibel.distanthorizons.common.render.openGl.terrain.GlModelQuadTable;
import com.seibel.distanthorizons.common.render.openGl.test.GlTestTriangleRenderer;
import com.seibel.distanthorizons.core.dependencyInjection.ModAccessorInjector;
import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import com.seibel.distanthorizons.core.wrapperInterfaces.modAccessor.IIrisAccessor;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.AbstractDhApiRenderDefinition;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiGenericObjectVertexBufferContainer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiTerrainContainerUniformBufferWrapper;
import com.seibel.distanthorizons.coreapi.interfaces.dependencyInjection.IOverrideInjector;
import org.lwjgl.opengl.GL11;

import java.io.File;
import java.util.Locale;

import static com.seibel.distanthorizons.lwjgl.LWJGLServiceProvider.LWJGL;

public class GlDhRenderApiDefinition extends AbstractDhApiRenderDefinition
{
	private static final IIrisAccessor IRIS_ACCESSOR = ModAccessorInjector.INSTANCE.get(IIrisAccessor.class); 
	private static final DhLogger LOGGER = new DhLoggerBuilder().build();
	
	/** null until {@link #detectLodFormat()} has run */
	private static volatile Boolean useOldLodFormat = null;
	
	
	
	//============//
	// LOD format //
	//============//
	//region LOD format
	
	/** 
	 * Vantage: the indexed format needs RGBA16 textures, which OpenGL ES (MobileGlues) doesn't have in core. <br>
	 * Must be called on the render thread before this definition is bound, so no LOD is built before the format is known.
	 */
	public static void detectLodFormat()
	{
		if (useOldLodFormat != null)
		{
			return;
		}
		
		String glVersion = LWJGL.glGetString(GL11.GL_VERSION);
		String override = System.getProperty("vantage.lodFormat");
		boolean useOld;
		String reason;
		if ("old".equalsIgnoreCase(override) || "new".equalsIgnoreCase(override))
		{
			useOld = "old".equalsIgnoreCase(override);
			reason = "-Dvantage.lodFormat";
		}
		else
		{
			String glInfo = (glVersion + " " + LWJGL.glGetString(GL11.GL_RENDERER) + " " + LWJGL.glGetString(GL11.GL_VENDOR)).toLowerCase(Locale.ROOT);
			boolean glStringsMatch = glInfo.contains("opengl es") || glInfo.contains("mobileglues") 
				// a missing string means we can't be sure
				|| glInfo.contains("null");
			// MobileGlues can hide its name from the strings, so look for Android too
			boolean onAndroid = isAndroid();
			useOld = glStringsMatch || onAndroid;
			reason = onAndroid ? "Android detected" : (glStringsMatch ? "OpenGL ES detected" : "desktop OpenGL");
		}
		
		useOldLodFormat = useOld;
		LOGGER.info("Vantage LOD format: " + (useOld ? "old" : "new") + " (" + reason + ", " + glVersion + ")");
	}
	/** Pojav-style launchers and DroidBridge report Linux as the OS */
	private static boolean isAndroid()
	{
		return System.getenv("ANDROID_ROOT") != null 
			|| System.getenv("ANDROID_DATA") != null 
			|| System.getenv("POJAV_RENDERER") != null
			|| (System.getProperty("java.vendor", "") + System.getProperty("java.vm.vendor", "")).toLowerCase(Locale.ROOT).contains("android")
			|| new File("/system/build.prop").exists();
	}
	/** true if not detected yet, since the old formats work everywhere */
	public static boolean usesOldLodFormat() { return !Boolean.FALSE.equals(useOldLodFormat); }
	
	//endregion LOD format
	
	
	
	//=========//
	// getters //
	//=========//
	//region getters
	
	public String getName() { return "OpenGL"; }
	
	public EDhApiDepthDirection getDepthDirection() 
	{
		if (IRIS_ACCESSOR != null
			&& IRIS_ACCESSOR.isShaderPackInUse()
			&& !IRIS_ACCESSOR.isReverseZDuringShaders())
		{
			// reversed Z shouldn't be used when shaders are active
			// in order to maintain legacy behavior
			return EDhApiDepthDirection.FORWARD_Z; 
		}
		
		// reverse Z is better behavior going forward because it prevents
		// issues with clouds and other extremely far objects
		return EDhApiDepthDirection.REVERSE_Z;
	}
	
	public EDhApiDepthRange getDepthRange()
	{
		#if MC_VER <= MC_26_1_2
		return EDhApiDepthRange.NEG_ONE_TO_POS_ONE;
		#else
		// probably caused due to the starting changes to Vulkan
		return EDhApiDepthRange.ZERO_TO_POS_ONE;
		#endif
	}
	
	public EDhApiRenderingApi getRenderApi() { return EDhApiRenderingApi.OPEN_GL; }
	public boolean isNativeRenderer() { return true; }
	
	@Override
	public EDhApiTerrainVertexFormat getTerrainVertexFormat()
	{
		// old Iris reads the format without offsets
		boolean shaderPackInUse = (IRIS_ACCESSOR != null && IRIS_ACCESSOR.isShaderPackInUse());
		if (shaderPackInUse)
		{
			return EDhApiTerrainVertexFormat.POS_META_COLOR_MATERIAL_NORMAL_TEXTURE; 
		}
		else if (usesOldLodFormat())
		{
			return EDhApiTerrainVertexFormat.POS_META_COLOR_MATERIAL_NORMAL_TEXTURE_OFFSET;
		}
		else
		{
			return EDhApiTerrainVertexFormat.INDEXED_POS_TEXTURE_SIZE_COLORS_OFFSET_BLOCK_MATERIAL_META;
		}
	}
	
	@Override
	public int getPriority() { return IOverrideInjector.CORE_PRIORITY; }
	
	//endregion getters
	
	
	
	//============//
	// singletons //
	//============//
	//region singletons
	
	@Override public IDhApiMetaRenderer getMetaRenderer() { return GlDhMetaRenderer.INSTANCE; }
	@Override public IDhApiTerrainRenderer getTerrainRenderer() { return GlDhTerrainRenderer.INSTANCE; }
	@Override public IDhApiSsaoRenderer getSsaoRenderer() { return GlDhSSAORenderer.INSTANCE; }
	@Override public IDhApiFogRenderer getFogRenderer() { return GlDhFogRenderer.INSTANCE; }
	@Override public IDhApiFarFadeRenderer getFarFadeRenderer() { return GlDhFarFadeRenderer.INSTANCE; }
	@Override public IDhApiAntiAliasRenderer getAntiAliasRenderer() { return GlDhTaaRenderer.INSTANCE; }
	@Override public IDhApiDebugWireframeRenderer getDebugWireframeRenderer() { return GlDhDebugWireframeRenderer.INSTANCE; }
	@Override public IDhApiVanillaFadeRenderer getVanillaFadeRenderer() { return GlVanillaFadeRenderer.INSTANCE; }
	@Override public IDhApiTestTriangleRenderer getTestTriangleRenderer() { return GlTestTriangleRenderer.INSTANCE; }
	@Override public IDhApiGenericRenderer getGenericRenderer() { return GlGenericObjectRenderer.INSTANCE; }
	@Override public IDhApiBlockTextureAtlas getTextureAtlasWrapper() { return GlBlockTextureAtlas.INSTANCE; }
	/** only the indexed format reads the table */
	@Override public IDhApiModelTable getModelTableWrapper() { return usesOldLodFormat() ? null : GlModelQuadTable.INSTANCE; }
	
	//endregion singletons
	
	
	
	//===========//
	// factories //
	//===========//
	//region factories
	
	@Override public IDhApiVertexBufferWrapper createVboWrapper(String name) { return new GLVertexBuffer(); }
	@Override public IDhApiTerrainContainerUniformBufferWrapper createLodContainerUniformWrapper() { return new GlDummyUniformData(); }
	@Override public IDhApiGenericObjectVertexBufferContainer createGenericObjectVboContainer() { return new GlGenericObjectVertexContainer(); }
	
	//endregion factories
	
	
	
}
