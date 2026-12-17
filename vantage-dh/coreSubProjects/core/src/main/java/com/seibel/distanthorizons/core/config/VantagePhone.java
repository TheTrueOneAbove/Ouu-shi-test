/*
 *    This file is part of Vantage, a fork of the Distant Horizons mod (LGPL-3.0).
 *    Licensed under the GNU LGPL v3. See LICENSE.txt and LICENSE.LESSER.txt.
 */

package com.seibel.distanthorizons.core.config;

import java.io.File;
import java.util.Locale;

/**
 * Vantage: detects Android launchers (DroidBridge, Pojav-style) before any GL context exists,
 * so config defaults can be lighter on phones. Only defaults change: saved user settings win.
 */
public final class VantagePhone
{
	public static final boolean IS_PHONE = detect();

	private VantagePhone() { }

	public static <T> T pick(T phone, T desktop) { return IS_PHONE ? phone : desktop; }

	private static boolean detect()
	{
		if (Boolean.getBoolean("vantage.phone")) return true; // lets the desktop autotest exercise phone defaults
		if (System.getenv("ANDROID_ROOT") != null || System.getenv("ANDROID_DATA") != null || System.getenv("POJAV_RENDERER") != null) return true;
		String vendor = System.getProperty("java.vendor", "") + System.getProperty("java.vm.vendor", "");
		if (vendor.toLowerCase(Locale.ROOT).contains("android")) return true;
		return new File("/system/build.prop").exists() && new File("/system/bin/app_process").exists();
	}
}
