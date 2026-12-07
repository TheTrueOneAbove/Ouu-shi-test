package net.caffeinemc.mods.sodium.api.config.structure;
// Compile-time stub of Sodium's config API (the real one is provided by Sodium at runtime; not shipped).
import net.minecraft.network.chat.Component;
import java.util.function.Function;
public interface EnumOptionBuilder<E extends Enum<E>> extends StatefulOptionBuilder<E> {
	EnumOptionBuilder<E> setDefaultValue(E value);
	EnumOptionBuilder<E> setElementNameProvider(Function<E, Component> provider);
}
