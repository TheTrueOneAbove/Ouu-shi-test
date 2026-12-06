package dev.farview.platform;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Detects the platform we run on and picks tuned defaults.
 *
 * <p>Android launchers (DroidBridge, Pojav-style launchers, etc.) run the desktop game inside an Android
 * process, so the usual signals are the Android filesystem/env plus the SoC and GPU names.
 */
public final class DeviceProfile {
	public enum Kind {
		/** Snapdragon 8 Elite (SM8750, e.g. Galaxy S25 series) with Adreno 830. */
		SNAPDRAGON_8_ELITE("Snapdragon 8 Elite / Adreno 830"),
		/** Other recent high-end Android SoC. */
		MOBILE_HIGH("High-end mobile"),
		/** Any other Android device. */
		MOBILE("Mobile"),
		DESKTOP("Desktop");

		public final String label;

		Kind(String label) { this.label = label; }
	}

	public final Kind kind;
	public final boolean android;
	public final String socModel;
	public final int cpuCores;

	private static DeviceProfile instance;

	private DeviceProfile(Kind kind, boolean android, String socModel, int cpuCores) {
		this.kind = kind;
		this.android = android;
		this.socModel = socModel;
		this.cpuCores = cpuCores;
	}

	public static synchronized DeviceProfile get() {
		if (instance == null) instance = detect(null);
		return instance;
	}

	/** Refine detection once the GPU name is known (render thread, after device creation). */
	public static synchronized DeviceProfile refineWithGpu(String gpuName) {
		instance = detect(gpuName);
		return instance;
	}

	public boolean isMobile() {
		return kind != Kind.DESKTOP;
	}

	private static DeviceProfile detect(String gpuName) {
		int cores = Runtime.getRuntime().availableProcessors();
		boolean android = isAndroid();
		String soc = android ? readSocModel() : "";
		String gpu = gpuName == null ? "" : gpuName.toLowerCase(Locale.ROOT);
		Kind kind;
		if (!android && !gpu.contains("adreno") && !gpu.contains("mali") && !gpu.contains("powervr")) {
			kind = Kind.DESKTOP;
		} else if (soc.contains("SM8750") || soc.toLowerCase(Locale.ROOT).contains("8 elite") || gpu.contains("adreno (tm) 830") || gpu.contains("adreno 830")) {
			kind = Kind.SNAPDRAGON_8_ELITE;
		} else if (soc.startsWith("SM8") || gpu.matches(".*adreno.*(7[3-9]\\d|8\\d\\d).*") || gpu.contains("immortalis")) {
			kind = Kind.MOBILE_HIGH;
		} else {
			kind = Kind.MOBILE;
		}
		return new DeviceProfile(kind, android, soc, cores);
	}

	private static boolean isAndroid() {
		if (System.getenv("ANDROID_ROOT") != null || System.getenv("ANDROID_DATA") != null) return true;
		if (System.getenv("POJAV_RENDERER") != null) return true;
		String vendor = System.getProperty("java.vendor", "") + System.getProperty("java.vm.vendor", "");
		if (vendor.toLowerCase(Locale.ROOT).contains("android")) return true;
		return new File("/system/build.prop").exists() && new File("/system/bin/app_process").exists();
	}

	private static String readSocModel() {
		String v = getprop("ro.soc.model");
		if (v.isEmpty()) v = getprop("ro.board.platform");
		if (v.isEmpty()) {
			try {
				Path p = Path.of("/sys/devices/soc0/machine");
				if (Files.isReadable(p)) v = Files.readString(p).trim();
			} catch (Exception ignored) {
			}
		}
		return v;
	}

	private static String getprop(String key) {
		try {
			Process p = new ProcessBuilder("getprop", key).redirectErrorStream(true).start();
			try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
				String line = r.readLine();
				p.waitFor(500, TimeUnit.MILLISECONDS);
				return line == null ? "" : line.trim();
			}
		} catch (Exception e) {
			return "";
		}
	}

	@Override
	public String toString() {
		return kind.label + (socModel.isEmpty() ? "" : " (" + socModel + ")") + ", " + cpuCores + " cores";
	}
}
