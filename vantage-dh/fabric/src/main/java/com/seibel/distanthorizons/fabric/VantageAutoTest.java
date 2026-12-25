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
import net.minecraft.client.KeyMapping;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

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
	/** env VANTAGE_PORTALS=true: look, build and walk through an Immersive Portals nether portal; needs autotest.sh's portals argument */
	private static final boolean PORTALS = Boolean.parseBoolean(System.getenv("VANTAGE_PORTALS"));
	private static final int FLOOR = 281; // feet height at the portal: clear of terrain and clouds
	private static final Set<String> screens = new LinkedHashSet<>(); // every screen seen since the current walk began
	private static double limit, crossed; // time the current wait fails; time the walk reached the other dimension (0 = not yet)
	private static long left; // nanoTime of the last tick in the old dimension (0 = never seen there)
	private static final int[] views = new int[3]; // since the last screenshot: ticks, ticks with the portal entity, ticks after a frame that drew a portal
	private static BlockPos far; // first block behind the portal, at feet height, in the nether
	private static long t0 = System.nanoTime();
	private static double next = 40; // AB: time of the next step; 40 s for LODs to settle
	private static int x, z, ground;
	
	static void tick(Minecraft mc)
	{
		try { step(mc); }
		catch (Throwable t) { LOG.error("VANTAGE-AUTOTEST FAIL in stage " + stage, t); if (PORTALS) end(mc); else mc.stop(); }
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
		double s = (System.nanoTime() - t0) / 1e9;
		if (PORTALS)
		{
			// before the null check: a loading screen can show while there is no player
			if (screen != null) screens.add(screen.getClass().getSimpleName());
			if (s > 500 && stage < 99) { check(false, "finished in time", "stage " + stage + " screen " + screen); end(mc); }
			if (stage >= 3 && mc.player != null && mc.level != null) portals(mc, s);
			return;
		}
		if (stage < 3 || mc.player == null) return;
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
	
	/** frame along X at z, player on the -z side looking +z; the opening is 30 x 6, vanilla's limit is 21 */
	private static void portals(Minecraft mc, double s) throws Exception
	{
		if (stage >= 6 && stage <= 9)
		{
			walkTo(mc, stage == 6 || stage == 9 ? z - 11.5 : z - 1);
			views[0]++;
			if (findPortal(mc) != null) views[1]++;
			if (!((List<?>) Class.forName("qouteall.imm_ptl.core.render.context_management.RenderStates").getField("lastPortalRenderInfos").get(null)).isEmpty()) views[2]++;
		}
		if (stage == 3 && s > 2)
		{
			mc.options.pauseOnLostFocus = false; // the pause screen would fail the no-screen check
			x = mc.player.getBlockX();
			z = mc.player.getBlockZ();
			cmd(mc, "difficulty peaceful");
			fill(mc, "overworld", x - 16, FLOOR - 1, z - 14, x + 15, FLOOR - 1, z - 1, "stone");
			fill(mc, "overworld", x - 16, FLOOR - 1, z, x + 15, FLOOR + 6, z, "obsidian");
			fill(mc, "overworld", x - 15, FLOOR, z, x + 14, FLOOR + 5, z, "air");
			next = s + 3;
			stage++;
		}
		else if (stage == 4 && s > next)
		{
			cmd(mc, "item replace entity @s weapon.mainhand with flint_and_steel");
			cmd(mc, "tp @s " + (x + 0.5) + " " + FLOOR + " " + (z - 1.0) + " 0 47"); // aims at the top of the bottom obsidian
			next = s + 3;
			limit = s + 180;
			stage++;
		}
		else if (stage == 5)
		{
			Entity portal = findPortal(mc);
			if (portal != null)
			{
				String size = get(portal, "getWidth") + " x " + get(portal, "getHeight") + " to " + get(portal, "getDestDim");
				check(size.matches("(30.0 x 6.0|6.0 x 30.0) .*") && get(portal, "getDestDim") == Level.NETHER, "portal lit", size);
				far = BlockPos.containing((Vec3) portal.getClass().getMethod("transformPoint", Vec3.class).invoke(portal, new Vec3(x + 0.5, FLOOR + 0.5, z + 1.5)));
				LOG.info("VANTAGE-AUTOTEST far side " + far);
				mc.player.setXRot(0);
				next = s + 40;
				stage++;
			}
			else if (s > limit) { check(false, "portal lit", "no NetherPortalEntity on the client after 180 s"); end(mc); }
			else if (s > next) { use(mc); next = s + 30; }
		}
		else if (stage == 6 && s > next)
		{
			shot(mc, "through portal");
			stats();
			cmd(mc, "item replace entity @s weapon.mainhand with stone");
			next = s + 6;
			limit = s + 60;
			stage++;
		}
		else if (stage == 7 && s > next)
		{
			// the support sits at eye height 3 blocks away, so the new block lands between it and the portal
			boolean placed = netherStone(mc, far.above());
			next = s + 4;
			if (placed || s > limit) { check(placed, "block placed through portal", far.above() + " IP target " + ipTarget()); stage++; }
			else if (netherStone(mc, far.offset(0, 1, 1))) { LOG.info("VANTAGE-AUTOTEST use, IP target " + ipTarget()); use(mc); }
			else
			{
				// never touch the portal's own layer, that breaks it
				fill(mc, "the_nether", far.getX() - 3, far.getY() - 1, far.getZ(), far.getX() + 3, far.getY() - 1, far.getZ() + 13, "stone");
				fill(mc, "the_nether", far.getX() - 3, far.getY(), far.getZ(), far.getX() + 3, far.getY() + 4, far.getZ() + 13, "air");
				fill(mc, "the_nether", far.getX(), far.getY() + 1, far.getZ() + 1, far.getX(), far.getY() + 1, far.getZ() + 1, "stone");
			}
		}
		else if (stage == 8 && s > next) { shot(mc, "block placed through portal"); checkStoneVisible(mc); next = s + 10; stage++; }
		else if (stage == 9 && s > next)
		{
			shot(mc, "through portal, nether cleared");
			fill(mc, "the_nether", far.getX(), far.getY() + 1, far.getZ(), far.getX(), far.getY() + 1, far.getZ() + 1, "air"); // out of the way
			cmd(mc, "effect give @s fire_resistance 1000 0 true"); // nether lava may flow in
			cmd(mc, "effect give @s resistance 1000 4 true");
			cmd(mc, "gamemode survival");
			mc.options.keyDown.setDown(false);
			startWalk(s);
		}
		else if ((stage == 10 || stage == 13) && s > next)
		{
			boolean there = mc.level.dimension() == (stage == 10 ? Level.NETHER : Level.OVERWORLD);
			if (!there && crossed == 0) left = System.nanoTime();
			if (there && crossed == 0)
			{
				crossed = s;
				check(left != 0, walk(), left == 0 ? "was already there before walking" : (System.nanoTime() - left) / 1000000 + " ms from the last tick in the old dimension to the first in the new one");
			}
			mc.options.keyUp.setDown(crossed == 0); // every tick: focus changes release keys
			if (crossed == 0 && s > limit) { check(false, walk(), "still at " + mc.player.position() + " after 60 s, screens " + screens); end(mc); }
			else if (crossed != 0 && s > crossed + 1) { shot(mc, "after " + walk()); stage++; }
		}
		else if ((stage == 11 || stage == 14) && s > crossed + 5)
		{
			check(screens.isEmpty(), walk() + " without a screen", "seen " + screens);
			check(mc.level.dimension() == (stage == 11 ? Level.NETHER : Level.OVERWORLD), walk() + " kept", "5 s later in " + mc.level.dimension());
			if (stage == 14) mc.player.setYRot(0); // back to the portal
			next = s + 5;
			stage++;
		}
		else if (stage == 12 && s > crossed + 30)
		{
			shot(mc, "nether 30 s later");
			stats();
			mc.player.setYRot(180);
			mc.player.setXRot(0);
			startWalk(s);
		}
		else if (stage == 15 && s > next)
		{
			check(findPortal(mc) != null, "portal still there after the round trip", "player at " + mc.player.position());
			shot(mc, "through portal after the round trip");
			end(mc);
		}
	}
	
	/** the placed block fills the middle of the screen: grey, unlike the sky or the nether's red fog */
	private static void checkStoneVisible(Minecraft mc)
	{
		#if MC_VER >= MC_26_3_0
		Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), image ->
		{
			int c = image.getPixel(image.getWidth() * 9 / 16, image.getHeight() / 2); // beside the crosshair
			image.close();
			int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
			check(Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) < 30 && g > 40, "placed block visible through portal", "rgb " + r + " " + g + " " + b);
		});
		#endif
	}
	
	private static String walk() { return stage < 13 ? "walk to nether" : "walk back"; }
	
	private static void startWalk(double s)
	{
		screens.clear();
		crossed = left = 0;
		next = s + 3;
		limit = s + 63;
		stage++;
	}
	
	/** the portal face the player looks at; each frame has one entity per face */
	private static Entity findPortal(Minecraft mc) throws Exception
	{
		for (Entity e : mc.level.entitiesForRendering())
			if (e.getClass().getName().equals("qouteall.imm_ptl.core.portal.nether_portal.NetherPortalEntity") && e.distanceToSqr(x, FLOOR, z) < 400 && (boolean) get(e, "isPortalValid") && ((Vec3) get(e, "getNormal")).z < 0) return e;
		return null;
	}
	
	private static Object get(Object o, String method) throws Exception { return o.getClass().getMethod(method).invoke(o); }
	
	/** what Immersive Portals thinks the crosshair hits behind the portal, null if nothing */
	private static Object ipTarget() throws Exception { return Class.forName("qouteall.imm_ptl.core.block_manipulation.BlockManipulationClient").getMethod("getDebugString").invoke(null); }
	
	private static boolean netherStone(Minecraft mc, BlockPos pos) { return mc.getSingleplayerServer().getLevel(Level.NETHER).getBlockState(pos).getBlock() == Blocks.STONE; }
	
	/** one press of the use key: handled in Minecraft.handleKeybinds, where Immersive Portals hooks in */
	private static void use(Minecraft mc) { KeyMapping.click(mc.options.keyUse.getDefaultKey()); }
	
	/** no /tp once the portal is lit: Immersive Portals then sends the portal again and the client sometimes ends up without it, also with far terrain off */
	private static void walkTo(Minecraft mc, double target)
	{
		mc.options.keyUp.setDown(mc.player.getZ() < target - 0.25);
		mc.options.keyDown.setDown(mc.player.getZ() > target + 0.25);
	}
	
	private static void fill(Minecraft mc, String dim, int x1, int y1, int z1, int x2, int y2, int z2, String block)
	{
		cmd(mc, "execute in minecraft:" + dim + " run fill " + x1 + " " + y1 + " " + z1 + " " + x2 + " " + y2 + " " + z2 + " " + block);
	}
	
	private static void check(boolean ok, String what, String details)
	{
		if (ok) LOG.info("VANTAGE-AUTOTEST PASS " + what + " (" + details + ")");
		else LOG.error("VANTAGE-AUTOTEST FAIL " + what + " " + details);
	}
	
	private static void end(Minecraft mc)
	{
		mc.options.keyUp.setDown(false);
		LOG.info("VANTAGE-AUTOTEST done");
		mc.stop();
		stage = 99;
	}
	
	private static void cmd(Minecraft mc, String c)
	{
		LOG.info("VANTAGE-AUTOTEST cmd /" + c);
		mc.player.connection.sendCommand(c);
	}
	
	private static void shot(Minecraft mc, String name)
	{
		LOG.info("VANTAGE-AUTOTEST screenshot " + name + " fps " + mc.getFps() + (PORTALS ? " portal drawn in " + views[2] + " of " + views[0] + " ticks, entity in " + views[1] : ""));
		java.util.Arrays.fill(views, 0);
		Screenshot.grab(mc, false);
	}
	
	private static void stats()
	{
		List<String> lines = new ArrayList<>();
		F3Screen.addStringToDisplay(lines);
		for (String l : lines) LOG.info("VANTAGE-AUTOTEST stats " + l);
	}
}
