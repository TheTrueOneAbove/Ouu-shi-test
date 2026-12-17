package dev.farview.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Dev-only scripted run (-Dvantage.autotest=1): new world, fly, screenshots, stats, quit. Driven by tools/autotest.sh. */
final class AutoTest {
	private static final boolean ON = Boolean.getBoolean("vantage.autotest");
	private static final Logger LOG = LoggerFactory.getLogger("VANTAGE-AUTOTEST");
	private static int stage, ticks;
	private static long t0;

	static void tick(Minecraft mc) {
		if (!ON) return;
		try {
			step(mc);
		} catch (Throwable t) {
			LOG.error("FAIL in stage " + stage, t);
			mc.stop();
		}
	}

	private static void step(Minecraft mc) throws Exception {
		var screen = mc.gui.screen();
		if (++ticks % 200 == 0) LOG.info("tick " + ticks + " stage " + stage + " screen " + (screen == null ? "none" : screen.getClass().getSimpleName()) + " fps " + mc.getFps());
		if (stage == 0 && screen instanceof TitleScreen) {
			stage = 1;
			CreateWorldScreen.openFresh(mc, () -> {});
		} else if (stage == 1 && screen instanceof CreateWorldScreen cs) {
			stage = 2;
			WorldCreationUiState ui = cs.getUiState();
			ui.setName("vantage-test");
			ui.setSeed("vantage");
			ui.setGameMode(WorldCreationUiState.SelectedGameMode.CREATIVE);
			ui.setAllowCommands(true);
			var create = CreateWorldScreen.class.getDeclaredMethod("onCreate");
			create.setAccessible(true);
			create.invoke(cs);
		} else if (stage == 2 && mc.player != null && mc.level != null && screen == null) {
			stage = 3;
			t0 = System.nanoTime();
			LOG.info("world joined");
		}
		if (stage < 3 || mc.player == null) return;
		double s = (System.nanoTime() - t0) / 1e9;
		var p = mc.player;
		p.getAbilities().flying = true;
		// Each stage runs once when its time is reached.
		if (stage == 3 && s > 2) { cmd(mc, "tp @s ~ 160 ~ 0 10"); stage++; }
		else if (stage == 4 && s > 60) { shot(mc, "1 horizon"); p.setYRot(180); stage++; }
		else if (stage == 5 && s > 66) { shot(mc, "2 behind"); p.setXRot(50); stage++; }
		else if (stage == 6 && s > 72) { shot(mc, "3 down"); stats(); cmd(mc, "tp @s ~3000 160 ~ 0 10"); stage++; }
		else if (stage == 7 && s > 150) { shot(mc, "4 after teleport"); stats(); stage++; }
		else if (stage == 8 && s > 153) { LOG.info("done"); mc.stop(); stage++; }
	}

	private static void cmd(Minecraft mc, String c) {
		LOG.info("cmd /" + c);
		mc.player.connection.sendCommand(c);
	}

	private static void shot(Minecraft mc, String name) {
		LOG.info("screenshot " + name + " fps " + mc.getFps());
		Screenshot.grab(mc, false);
	}

	private static void stats() {
		FarViewClient.stats(m -> LOG.info("stats " + m));
	}
}
