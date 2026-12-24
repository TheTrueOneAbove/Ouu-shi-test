/*  This file is part of Vantage, a fork of the Distant Horizons mod (LGPL-3.0). */
package com.seibel.distanthorizons.fabric;

import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.logging.f3.F3Screen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.world.level.levelgen.Heightmap;
import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;

import java.util.ArrayList;
import java.util.List;

/** Dev-only scripted run (-Dvantage.autotest=true): new world, fly, screenshots, stats, quit. Driven by tools/autotest.sh. */
final class VantageAutoTest
{
	static final boolean ON = Boolean.getBoolean("vantage.autotest");
	private static final DhLogger LOG = new DhLoggerBuilder().build(); // slf4j is relocated in the shadow jar
	private static int stage, ticks;
	private static final String BORDER = System.getenv("VANTAGE_BORDER"); // e.g. 2000 to check LODs stop at the border
	/** env VANTAGE_FLY=true: jump into far coarse LODs, to catch near sections that never refresh */
	private static final boolean FLY = Boolean.parseBoolean(System.getenv("VANTAGE_FLY"));
	/** env VANTAGE_REUSE=true: reopen the last test world and stand still, e.g. to check a world after removing SeedGen */
	private static final boolean REUSE = Boolean.parseBoolean(System.getenv("VANTAGE_REUSE"));
	/** env VANTAGE_AB=true: frozen world, 3 camera poses, shots A A B A (A = -Dvantage.noFaceCull=true); compare with pixdiff.py */
	private static final boolean AB = Boolean.parseBoolean(System.getenv("VANTAGE_AB"));
	private static long t0;
	private static double next = 40; // AB: time of the next step; 40 s for LODs to settle
	private static int x, z, ground;
	
	static void tick(Minecraft mc)
	{
		try { step(mc); }
		catch (Throwable t) { LOG.error("VANTAGE-AUTOTEST FAIL in stage " + stage, t); mc.stop(); }
	}
	
	private static void step(Minecraft mc) throws Exception
	{
		#if MC_VER >= MC_26_2_0
		Screen screen = mc.gui.screen();
		#else
		Screen screen = mc.screen;
		#endif
		if (++ticks % 200 == 0) LOG.info("VANTAGE-AUTOTEST tick " + ticks + " stage " + stage + " screen " + (screen == null ? "none" : screen.getClass().getSimpleName()) + " fps " + mc.getFps());
		// -Dvantage.menushot: open the World Generator config page, screenshot it, quit
		if (Boolean.getBoolean("vantage.menushot"))
		{
			if (stage == 0 && screen instanceof TitleScreen) { stage = 100; com.seibel.distanthorizons.common.wrappers.gui.DhScreenUtil.setScreen(com.seibel.distanthorizons.common.wrappers.gui.classicConfig.ClassicConfigGUI.getScreen(screen, "common.worldGenerator")); ticks = 0; }
			else if (stage == 100 && ticks > 60) { shot(mc, "menu"); stage++; }
			else if (stage == 101 && ticks > 80) { LOG.info("VANTAGE-AUTOTEST done"); mc.stop(); stage++; }
			return;
		}
		if (stage == 0 && screen instanceof TitleScreen)
		{
			stage = REUSE ? 2 : 1;
			if (REUSE) mc.createWorldOpenFlows().openWorld("vantage-test", () -> LOG.error("VANTAGE-AUTOTEST FAIL world didn't open"));
			else CreateWorldScreen.openFresh(mc, () -> {});
		}
		else if (stage == 1 && screen instanceof CreateWorldScreen)
		{
			CreateWorldScreen cs = (CreateWorldScreen) screen;
			stage = 2;
			WorldCreationUiState ui = cs.getUiState();
			ui.setName("vantage-test");
			ui.setSeed("vantage");
			ui.setGameMode(WorldCreationUiState.SelectedGameMode.CREATIVE);
			ui.setAllowCommands(true);
			java.lang.reflect.Method create = CreateWorldScreen.class.getDeclaredMethod("onCreate");
			create.setAccessible(true);
			create.invoke(cs);
		}
		else if (stage == 2 && mc.player != null && mc.level != null && screen == null)
		{
			stage = 3;
			t0 = System.nanoTime();
			LOG.info("VANTAGE-AUTOTEST world joined");
		}
		if (stage < 3 || mc.player == null) return;
		double s = (System.nanoTime() - t0) / 1e9;
		mc.player.getAbilities().flying = true;
		if (AB) { ab(mc, s); return; }
		if (FLY) { fly(mc, s); return; }
		if (REUSE) { watch(mc, s, 0); return; }
		// each stage runs once when its time is reached
		if (stage == 3 && s > 2) { cmd(mc, "tp @s ~ 160 ~ 0 10"); if (BORDER != null) cmd(mc, "worldborder set " + BORDER); stage++; }
		else if (stage == 4 && s > 60) { shot(mc, "1 horizon"); mc.player.setYRot(180); stage++; }
		else if (stage == 5 && s > 66) { shot(mc, "2 behind"); mc.player.setXRot(50); stage++; }
		else if (stage == 6 && s > 72) { shot(mc, "3 down"); stats(); cmd(mc, "tp @s ~3000 160 ~ 0 10"); stage++; }
		else if (stage == 7 && s > 150) { shot(mc, "4 after teleport"); stats(); stage++; }
		else if (stage == 8 && s > 153) { LOG.info("VANTAGE-AUTOTEST done"); mc.stop(); stage++; }
	}
	
	private static void ab(Minecraft mc, double s) throws Exception
	{
		if (stage == 3 && s > 2)
		{
			for (String rule : new String[] { "advance_time", "advance_weather", "spawn_mobs", "mob_drops" }) cmd(mc, "gamerule " + rule + " false");
			cmd(mc, "gamerule random_tick_speed 0");
			cmd(mc, "time set 6000");
			cmd(mc, "weather clear");
			cmd(mc, "kill @e[type=!player]");
			#if MC_VER >= MC_26_2_0
			if (!mc.gui.hud.isHidden()) mc.gui.hud.toggle();
			#else
			mc.options.hideGui = true;
			#endif
			mc.options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF);
			Config.Client.Advanced.Graphics.enableAntiAliasing.set(false);
			Config.Client.Advanced.Graphics.GenericRendering.enableCloudRendering.set(false); // DH clouds drift too
			x = mc.player.getBlockX();
			z = mc.player.getBlockZ();
			ground = mc.level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
			cmd(mc, "tp @s " + x + " 200 " + z + " 0 5");
			stage++;
		}
		else if (stage >= 4 && stage <= 19 && s > next)
		{
			int pose = (stage - 4) / 5, step = (stage - 4) % 5;
			if (pose == 3) { stats(); LOG.info("VANTAGE-AUTOTEST done"); mc.stop(); }
			else if (step == 0)
			{
				if (pose == 0) cmd(mc, "tick freeze");
				String[] at = { "200 " + z + " 0 5", (ground + 3) + " " + z + " 0 -30", "200 " + z + " 0 90" };
				cmd(mc, "tp @s " + x + " " + at[pose]);
				System.setProperty("vantage.noFaceCull", "true");
				next = s + 10;
			}
			else
			{
				shot(mc, "ab pose" + (pose + 1) + " " + new String[] { "A1", "A2", "B", "A3" }[step - 1]);
				System.setProperty("vantage.noFaceCull", String.valueOf(step != 2)); // step 3 is the B shot
				next = s + 4; // >= 10 frames at 2.5 fps, and a new screenshot file name
			}
			stage++;
		}
	}
	
	/** 60 s so coarse far LODs exist, then jump into them and watch the terrain sharpen */
	private static void fly(Minecraft mc, double s) throws Exception
	{
		if (stage == 3 && s > 2) { cmd(mc, "tp @s ~ 150 ~ 0 30"); stage++; }
		else if (stage == 4 && s > 60) { stats(); cmd(mc, "tp @s ~1500 150 ~ 0 30"); stage++; }
		else if (stage >= 5) watch(mc, s, 60);
	}
	
	/** screenshots 25, 50, 75 and 100 s after the given time, then quit */
	private static void watch(Minecraft mc, double s, int start) throws Exception
	{
		if (stage < 5) stage = 5;
		if (stage <= 8 && s > start + (stage - 4) * 25) { shot(mc, "watch " + (stage - 4) * 25 + "s"); stats(); stage++; }
		else if (stage == 9 && s > start + 103) { LOG.info("VANTAGE-AUTOTEST done"); mc.stop(); stage++; }
	}
	
	private static void cmd(Minecraft mc, String c)
	{
		LOG.info("VANTAGE-AUTOTEST cmd /" + c);
		mc.player.connection.sendCommand(c);
	}
	
	private static void shot(Minecraft mc, String name)
	{
		LOG.info("VANTAGE-AUTOTEST screenshot " + name + " fps " + mc.getFps());
		Screenshot.grab(mc, false);
	}
	
	private static void stats()
	{
		List<String> lines = new ArrayList<>();
		F3Screen.addStringToDisplay(lines);
		for (String l : lines) LOG.info("VANTAGE-AUTOTEST stats " + l);
	}
}
