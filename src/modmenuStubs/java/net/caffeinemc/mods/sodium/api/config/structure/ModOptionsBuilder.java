package net.caffeinemc.mods.sodium.api.config.structure;
// Compile-time stub of Sodium's config API (the real one is provided by Sodium at runtime; not shipped).
public interface ModOptionsBuilder {
	ModOptionsBuilder setName(String name);
	ModOptionsBuilder setVersion(String version);
	ModOptionsBuilder setColorTheme(ColorThemeBuilder theme);
	ModOptionsBuilder addPage(PageBuilder page);
}
