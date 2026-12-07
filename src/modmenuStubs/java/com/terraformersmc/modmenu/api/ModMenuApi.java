package com.terraformersmc.modmenu.api;

/** Compile-time stub of Mod Menu's API (the real one is provided by Mod Menu at runtime; not shipped). */
public interface ModMenuApi {
	default ConfigScreenFactory<?> getModConfigScreenFactory() {
		return screen -> null;
	}
}
