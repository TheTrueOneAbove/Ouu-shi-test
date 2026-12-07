package dev.farview.v;

import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import dev.farview.FarView;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;

/**
 * Optional bridge to Iris through its public API ({@code net.irisshaders.iris.api.v0.IrisApi}), found by
 * reflection so FarView has no hard dependency on it.
 *
 * <p>Iris swaps any pipeline that a mod "assigns" for one of the shader pack's own programs. FarView
 * assigns its shader-pack pipelines to the pack's terrain and water programs, so LODs get the pack's
 * lighting, shadows-on-receivers, fog, reflections and so on, like Distant Horizons' and Voxy's
 * integrations.
 */
public final class IrisCompat {
	private static boolean probed;
	private static @Nullable Object api;
	private static @Nullable MethodHandle packInUse;
	private static boolean assigned;
	private static boolean broken;

	private IrisCompat() {}

	private static void probe() {
		if (probed) return;
		probed = true;
		if (!FabricLoader.getInstance().isModLoaded("iris")) return;
		try {
			Class<?> cls = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
			api = cls.getMethod("getInstance").invoke(null);
			packInUse = MethodHandles.publicLookup().findVirtual(cls, "isShaderPackInUse", MethodType.methodType(boolean.class));
			FarView.LOG.info("Iris found: LODs will use the shader pack's terrain and water programs");
		} catch (Throwable t) {
			FarView.LOG.warn("Iris is installed but its API could not be used; LODs stay hidden while a shader pack is on", t);
			api = null;
		}
	}

	public static boolean present() {
		probe();
		return api != null;
	}

	/** True while a shader pack (not "off" or the internal vanilla pipeline) is active. */
	public static boolean shaderPackInUse() {
		probe();
		if (api == null || packInUse == null || broken) return false;
		try {
			return (boolean) packInUse.invoke(api);
		} catch (Throwable t) {
			broken = true;
			FarView.LOG.warn("Iris API call failed", t);
			return false;
		}
	}

	/** The shader-pack terrain vertex layout from Iris itself when available (exact program match). */
	public static @Nullable VertexFormat irisTerrainFormat() {
		try {
			Object f = Class.forName("net.irisshaders.iris.vertices.IrisVertexFormats").getField("TERRAIN").get(null);
			return f instanceof VertexFormat vf ? vf : null;
		} catch (Throwable t) {
			return null;
		}
	}

	/**
	 * Register FarView's shader-pack pipelines with Iris (once per game session).
	 * @return false if Iris refused, in which case shader-pack mode must not be used
	 */
	public static boolean assign(RenderPipeline solid, RenderPipeline water) {
		if (assigned) return !broken;
		assigned = true;
		probe();
		if (api == null) return false;
		try {
			Class<?> programs = Class.forName("net.irisshaders.iris.api.v0.IrisProgram");
			MethodHandle assign = MethodHandles.publicLookup().findVirtual(Class.forName("net.irisshaders.iris.api.v0.IrisApi"),
				"assignPipeline", MethodType.methodType(void.class, RenderPipeline.class, programs));
			assign.invoke(api, solid, enumValue(programs, "TERRAIN_SOLID"));
			assign.invoke(api, water, enumValue(programs, "TRANSLUCENT"));
			return true;
		} catch (Throwable t) {
			broken = true;
			FarView.LOG.warn("Could not register LOD pipelines with Iris; LODs stay hidden while a shader pack is on", t);
			return false;
		}
	}

	private static @Nullable MethodHandle blockIds;

	/**
	 * The shader pack's id for a block state (its block.properties), as Iris puts in mc_Entity, or -1. This is
	 * how packs recognise water for waves and reflections.
	 */
	public static int blockId(net.minecraft.world.level.block.state.BlockState state) {
		probe();
		if (api == null) return -1;
		try {
			if (blockIds == null) {
				Class<?> c = Class.forName("net.irisshaders.iris.shaderpack.materialmap.WorldRenderingSettings");
				Object inst = c.getField("INSTANCE").get(null);
				blockIds = MethodHandles.publicLookup().findVirtual(c, "getBlockStateIds",
					MethodType.methodType(it.unimi.dsi.fastutil.objects.Object2IntMap.class)).bindTo(inst);
			}
			Object map = blockIds.invoke();
			if (!(map instanceof it.unimi.dsi.fastutil.objects.Object2IntMap<?> m)) return -1;
			@SuppressWarnings("unchecked")
			var ids = (it.unimi.dsi.fastutil.objects.Object2IntMap<Object>) m;
			return ids.containsKey(state) ? ids.getInt(state) : -1;
		} catch (Throwable t) {
			return -1;
		}
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	private static Object enumValue(Class<?> cls, String name) {
		return Enum.valueOf((Class) cls, name);
	}
}
