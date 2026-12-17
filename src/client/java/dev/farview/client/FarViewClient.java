package dev.farview.client;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import dev.farview.FarView;
import dev.farview.config.FarViewConfig;
import dev.farview.core.LodWorld;
import dev.farview.platform.DeviceProfile;
import dev.farview.render.LodRenderer;
import dev.farview.work.Workers;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.network.chat.Component;

public final class FarViewClient implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		FarView.init();
		ClientChunkEvents.CHUNK_LOAD.register(FarView::onChunkLoad);
		ClientChunkEvents.CHUNK_UNLOAD.register(FarView::onChunkUnload);
		ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			FarView.tick();
			AutoTest.tick(mc);
		});
		net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents.ALLOW_GAME.register((msg, overlay) -> overlay || !FarView.onGameMessage(msg));
		ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> FarView.shutdown());
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, ctx) -> dispatcher.register(
			literal("vantage")
				.executes(FarViewClient::stats)
				.then(literal("stats").executes(FarViewClient::stats))
				.then(literal("reload").executes(c -> {
					FarView.reloadConfig();
					return say(c, "Config reloaded from " + FarViewConfig.path());
				}))
				.then(literal("toggle").executes(c -> {
					FarViewConfig cfg = FarView.config();
					cfg.enabled = !cfg.enabled;
					cfg.save();
					FarView.reloadConfig();
					return say(c, "LODs " + (cfg.enabled ? "enabled" : "disabled"));
				}))
				.then(literal("distance").then(argument("chunks", IntegerArgumentType.integer(16, FarViewConfig.MAX_LOD_CHUNKS)).executes(c -> {
					FarViewConfig cfg = FarView.config();
					cfg.lodDistanceChunks = IntegerArgumentType.getInteger(c, "chunks");
					cfg.save();
					FarView.reloadConfig();
					return say(c, "LOD distance set to " + cfg.lodDistanceChunks + " chunks");
				})))
				.then(literal("autogen").executes(c -> {
					FarViewConfig cfg = FarView.config();
					cfg.generator = !cfg.generator;
					cfg.save();
					FarView.reloadConfig();
					return say(c, "Auto-generating LODs " + (cfg.generator ? "on" : "off (only LODs you have visited or saved are shown)"));
				}))
				.then(literal("seed")
					.then(literal("clear").executes(c -> {
						FarViewConfig cfg = FarView.config();
						cfg.serverSeeds.remove(FarView.currentWorldId());
						cfg.save();
						FarView.reloadConfig();
						return say(c, "Seed forgotten for this server");
					}))
					.then(argument("seed", com.mojang.brigadier.arguments.LongArgumentType.longArg()).executes(c -> {
						FarViewConfig cfg = FarView.config();
						cfg.serverSeeds.put(FarView.currentWorldId(), com.mojang.brigadier.arguments.LongArgumentType.getLong(c, "seed"));
						cfg.save();
						FarView.reloadConfig();
						return say(c, "Seed saved: LODs for this server are now generated from it (vanilla Overworld/Nether only)");
					})))
				.then(qualityCommand())
				.then(literal("purge").executes(c -> {
					FarView.purge();
					return say(c, "Stored LODs for this dimension deleted; regenerating");
				}))));
	}

	/** /vantage quality lowest|low|medium|high|rtx_5090 */
	private static com.mojang.brigadier.builder.LiteralArgumentBuilder<FabricClientCommandSource> qualityCommand() {
		var node = literal("quality");
		for (FarViewConfig.GenDetail q : FarViewConfig.GenDetail.values()) {
			node.then(literal(q.name().toLowerCase(java.util.Locale.ROOT)).executes(c -> {
				FarViewConfig cfg = FarView.config();
				cfg.applyQuality(q);
				cfg.save();
				FarView.reloadConfig();
				return say(c, "LOD Quality: " + q.label);
			}));
		}
		return node;
	}

	private static int say(CommandContext<FabricClientCommandSource> c, String msg) {
		c.getSource().sendFeedback(Component.literal("[Vantage] " + msg));
		return 1;
	}

	private static int stats(CommandContext<FabricClientCommandSource> c) {
		stats(m -> say(c, m));
		return 1;
	}

	static void stats(java.util.function.Consumer<String> out) {
		FarViewConfig cfg = FarView.config();
		LodWorld w = FarView.world();
		LodRenderer r = FarView.renderer();
		Workers wk = FarView.workers();
		out.accept("device " + DeviceProfile.get() + ", enabled " + cfg.enabled + ", LOD quality " + cfg.rGenDetail.label
			+ (cfg.customized() ? " (custom)" : "") + ", radius " + (cfg.rLodDistanceBlocks / 16) + " chunks"
			+ (r != null && r.backend().perNodeDraws() ? ", shader-pack mode" : "")
			+ (r != null ? String.format(", adaptive detail %.0f%%", r.quality() * 100) : ""));
		if (r != null) {
			out.accept(String.format("gpu %s (%s, %s draws), arena %.1f/%.1f MB in %d free gaps, drawn %d nodes, culled %d, %d draws, %.2fM quads, upload %d KB/frame, unuploaded meshes %.1f MB",
				r.backend().deviceName(), r.backend().backendName(),
				r.backend().perNodeDraws() ? "per-node" : r.backend().supportsIndirect() && cfg.allowIndirectDraw ? "indirect" : "merged",
				r.arena().used() / 1048576.0, r.arena().size() / 1048576.0, r.arena().freeBlocks(),
				r.statDrawn, r.statCulled, r.statCommands, r.statQuads / 1e6, r.statUploadsKb, dev.farview.mesh.Mesh.LIVE_BYTES.get() / 1048576.0));
			StringBuilder lv = new StringBuilder("nodes per level (nearest block): ");
			for (int i = 0; i < r.statLevelNodes.length; i++) {
				if (r.statLevelNodes[i] > 0) lv.append(String.format("L%d %d (%.0f)  ", i, r.statLevelNodes[i], r.statLevelNear[i]));
			}
			out.accept(lv.toString());
		}
		if (w != null) {
			long gen = w.generatedNodes.get();
			out.accept(String.format("nodes %d, generated %d (%.2f ms avg), chunks ingested %d, meshed %d, generator %s",
				w.nodeCount(), gen, gen > 0 ? w.genNanos.get() / 1e6 / gen : 0.0, w.ingestedChunks.get(),
				w.meshedNodes.get(), w.hasGenerator() ? "on" : "off"));
		}
		if (wk != null) out.accept("workers " + wk.threads() + ", busy " + wk.active() + ", queued " + wk.queued()
			+ String.format(", frame %.1f ms", FarView.frameTimeMs()));
		if (r != null) out.accept(r.timing());
	}
}
