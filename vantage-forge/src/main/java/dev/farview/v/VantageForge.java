package dev.farview.v;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import dev.farview.FarView;
import dev.farview.config.FarViewConfig;
import dev.farview.core.LodWorld;
import dev.farview.platform.DeviceProfile;
import dev.farview.render.LodRenderer;
import dev.farview.work.Workers;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientChatReceivedEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;
import org.lwjgl.opengl.GL11;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

/** Forge entry point: wires the LOD renderer into the game's frame, chunk and command events. */
@Mod("farview")
public final class VantageForge {
	private static boolean oculus;

	public VantageForge() {
		if (FMLEnvironment.dist != Dist.CLIENT) return;
		FarView.init();
		MinecraftForge.EVENT_BUS.register(this);
		Runtime.getRuntime().addShutdownHook(new Thread(FarView::shutdown, "Vantage shutdown"));
		if (ModList.get().isLoaded("embeddium")) EmbeddiumPage.register();
		oculus = ModList.get().isLoaded("oculus") || ModList.get().isLoaded("iris");
	}

	@SubscribeEvent
	public void onTick(TickEvent.ClientTickEvent e) {
		if (e.phase == TickEvent.Phase.END) { FarView.tick(); AutoTest.tick(Minecraft.getInstance(), () -> stats(null)); }
	}

	@SubscribeEvent
	public void onChunkLoad(ChunkEvent.Load e) {
		if (e.getLevel() instanceof ClientLevel level && e.getChunk() instanceof LevelChunk chunk) FarView.onChunkLoad(level, chunk);
	}

	@SubscribeEvent
	public void onChunkUnload(ChunkEvent.Unload e) {
		if (e.getLevel() instanceof ClientLevel level && e.getChunk() instanceof LevelChunk chunk) FarView.onChunkUnload(level, chunk);
	}

	/**
	 * LODs are drawn right after the sky, before any terrain: with their own projection that reaches the LOD edge. The depth
	 * buffer is then cleared, so the real chunks (inside the vanilla render distance, where the LODs are cut away) draw on top.
	 */
	@SubscribeEvent
	public void onRender(RenderLevelStageEvent e) {
		if (e.getStage() != RenderLevelStageEvent.Stage.AFTER_SKY) return;
		if (oculus && OculusCompat.shadowPass()) return;
		try {
			org.joml.Matrix4f proj = e.getProjectionMatrix();
			float m11 = proj.m11(), m00 = proj.m00();
			if (m11 <= 0 || m00 <= 0) return;
			float fovRad = (float) (2.0 * Math.atan(1.0 / m11));
			FarView.setFov((float) Math.toDegrees(fovRad));
			FarView.setViewMatrix(new org.joml.Matrix4f(e.getPoseStack().last().pose()));
			float far = Math.max(FarView.farPlaneBlocks(), 512f);
			GpuBackend.PROJECTION.identity().setPerspective(fovRad, m11 / m00, 2.0f, far);
			float end = FarView.fogEndBlocks() > 0 ? FarView.fogEndBlocks() : far;
			GpuBackend.FOG[0] = 1.0e9f;
			GpuBackend.FOG[1] = 1.0e9f;
			GpuBackend.FOG[2] = FarView.fogEndBlocks() > 0 ? FarView.fogStartBlocks() : end * 0.75f;
			GpuBackend.FOG[3] = FarView.fogEndBlocks() > 0 ? FarView.fogFarBlocks() : end;
			FarView.beforeLevelRender();
			if (FarView.drawInPassGl()) {
				RenderSystem.depthMask(true);
				RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
			}
		} catch (Throwable t) {
			FarView.LOG.error("Vantage frame hook failed", t);
		}
	}

	/** Stretch the game's distance fog out to the LOD edge so real chunks fade into the same haze as the LODs. */
	@SubscribeEvent
	public void onFog(ViewportEvent.RenderFog e) {
		float end = FarView.fogEndBlocks();
		if (end <= 0 || e.getMode() != net.minecraft.client.renderer.FogRenderer.FogMode.FOG_TERRAIN) return;
		if (e.getType() != net.minecraft.world.level.material.FogType.NONE) return;
		if (end <= e.getFarPlaneDistance()) return; // LOD range shorter than vanilla: keep vanilla fog
		e.setNearPlaneDistance(FarView.fogStartBlocks());
		e.setFarPlaneDistance(FarView.fogFarBlocks());
		e.setCanceled(true);
	}

	@SubscribeEvent
	public void onChat(ClientChatReceivedEvent e) {
		if (FarView.onGameMessage(e.getMessage())) e.setCanceled(true);
	}

	// ---- /vantage ----

	@SubscribeEvent
	public void onCommands(RegisterClientCommandsEvent e) {
		CommandDispatcher<CommandSourceStack> d = e.getDispatcher();
		d.register(literal("vantage")
			.executes(VantageForge::stats)
			.then(literal("stats").executes(VantageForge::stats))
			.then(literal("reload").executes(c -> {
				FarView.reloadConfig();
				return say("Config reloaded from " + FarViewConfig.path());
			}))
			.then(literal("toggle").executes(c -> {
				FarViewConfig cfg = FarView.config();
				cfg.enabled = !cfg.enabled;
				cfg.save();
				FarView.reloadConfig();
				return say("LODs " + (cfg.enabled ? "enabled" : "disabled"));
			}))
			.then(literal("distance").then(argument("chunks", IntegerArgumentType.integer(16, FarViewConfig.MAX_LOD_CHUNKS)).executes(c -> {
				FarViewConfig cfg = FarView.config();
				cfg.lodDistanceChunks = IntegerArgumentType.getInteger(c, "chunks");
				cfg.save();
				FarView.reloadConfig();
				return say("LOD distance set to " + cfg.lodDistanceChunks + " chunks");
			})))
			.then(literal("autogen").executes(c -> {
				FarViewConfig cfg = FarView.config();
				cfg.generator = !cfg.generator;
				cfg.save();
				FarView.reloadConfig();
				return say("Auto-generating LODs " + (cfg.generator ? "on" : "off (only LODs you have visited or saved are shown)"));
			}))
			.then(literal("seed")
				.then(literal("clear").executes(c -> {
					FarViewConfig cfg = FarView.config();
					cfg.serverSeeds.remove(FarView.currentWorldId());
					cfg.save();
					FarView.reloadConfig();
					return say("Seed forgotten for this server");
				}))
				.then(argument("seed", LongArgumentType.longArg()).executes(c -> {
					FarViewConfig cfg = FarView.config();
					cfg.serverSeeds.put(FarView.currentWorldId(), LongArgumentType.getLong(c, "seed"));
					cfg.save();
					FarView.reloadConfig();
					return say("Seed saved: LODs for this server are now generated from it");
				})))
			.then(qualityCommand())
			.then(literal("purge").executes(c -> {
				FarView.purge();
				return say("Stored LODs for this dimension deleted; regenerating");
			})));
	}

	private static LiteralArgumentBuilder<CommandSourceStack> qualityCommand() {
		LiteralArgumentBuilder<CommandSourceStack> node = literal("quality");
		for (FarViewConfig.GenDetail q : FarViewConfig.GenDetail.values()) {
			node.then(literal(q.name().toLowerCase(java.util.Locale.ROOT)).executes(c -> {
				FarViewConfig cfg = FarView.config();
				cfg.applyQuality(q);
				cfg.save();
				FarView.reloadConfig();
				return say("LOD Quality: " + q.label);
			}));
		}
		return node;
	}

	private static int say(String msg) {
		if (AutoTest.ON) AutoTest.LOG.info("stats " + msg);
		Minecraft.getInstance().gui.getChat().addMessage(Component.literal("[Vantage] " + msg));
		return 1;
	}

	private static int stats(CommandContext<CommandSourceStack> c) {
		FarViewConfig cfg = FarView.config();
		LodWorld w = FarView.world();
		LodRenderer r = FarView.renderer();
		Workers wk = FarView.workers();
		say("device " + DeviceProfile.get() + ", enabled " + cfg.enabled + ", LOD quality " + cfg.rGenDetail.label
			+ (cfg.customized() ? " (custom)" : "") + ", radius " + (cfg.rLodDistanceBlocks / 16) + " chunks"
			+ (r != null ? String.format(", adaptive detail %.0f%%", r.quality() * 100) : ""));
		if (r != null) {
			say(String.format("gpu %s (%s, %s draws), arena %.1f/%.1f MB in %d free gaps, drawn %d nodes, culled %d, %d draws, %.2fM quads, upload %d KB/frame, unuploaded meshes %.1f MB",
				r.backend().deviceName(), r.backend().backendName(),
				r.backend().perNodeDraws() ? "per-node" : r.backend().supportsIndirect() && FarView.config().allowIndirectDraw ? "indirect" : "merged",
				r.arena().used() / 1048576.0, r.arena().size() / 1048576.0, r.arena().freeBlocks(),
				r.statDrawn, r.statCulled, r.statCommands, r.statQuads / 1e6, r.statUploadsKb, dev.farview.mesh.Mesh.LIVE_BYTES.get() / 1048576.0));
			StringBuilder lv = new StringBuilder("nodes per level (nearest block): ");
			for (int i = 0; i < r.statLevelNodes.length; i++) {
				if (r.statLevelNodes[i] > 0) lv.append(String.format("L%d %d (%.0f)  ", i, r.statLevelNodes[i], r.statLevelNear[i]));
			}
			say(lv.toString());
		}
		if (w != null) {
			long gen = w.generatedNodes.get();
			say(String.format("nodes %d, generated %d (%.2f ms avg), chunks ingested %d, meshed %d, generator %s",
				w.nodeCount(), gen, gen > 0 ? w.genNanos.get() / 1e6 / gen : 0.0, w.ingestedChunks.get(),
				w.meshedNodes.get(), w.hasGenerator() ? "on" : "off"));
		}
		if (wk != null) say("workers " + wk.threads() + ", busy " + wk.active() + ", queued " + wk.queued()
			+ String.format(", frame %.1f ms", FarView.frameTimeMs()));
		if (r != null) say(r.timing());
		return 1;
	}
}
