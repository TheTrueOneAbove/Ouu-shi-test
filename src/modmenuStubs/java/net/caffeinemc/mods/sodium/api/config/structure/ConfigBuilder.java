package net.caffeinemc.mods.sodium.api.config.structure;
// Compile-time stub of Sodium's config API (the real one is provided by Sodium at runtime; not shipped).
import net.minecraft.resources.Identifier;
public interface ConfigBuilder {
	ModOptionsBuilder registerOwnModOptions();
	ColorThemeBuilder createColorTheme();
	OptionPageBuilder createOptionPage();
	OptionGroupBuilder createOptionGroup();
	BooleanOptionBuilder createBooleanOption(Identifier id);
	IntegerOptionBuilder createIntegerOption(Identifier id);
	<E extends Enum<E>> EnumOptionBuilder<E> createEnumOption(Identifier id, Class<E> type);
}
