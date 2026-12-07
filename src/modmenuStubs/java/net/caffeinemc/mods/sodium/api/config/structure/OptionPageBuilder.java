package net.caffeinemc.mods.sodium.api.config.structure;
// Compile-time stub of Sodium's config API (the real one is provided by Sodium at runtime; not shipped).
import net.minecraft.network.chat.Component;
public interface OptionPageBuilder extends PageBuilder {
	OptionPageBuilder setName(Component name);
	OptionPageBuilder addOptionGroup(OptionGroupBuilder group);
}
