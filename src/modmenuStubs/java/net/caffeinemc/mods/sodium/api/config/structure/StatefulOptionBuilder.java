package net.caffeinemc.mods.sodium.api.config.structure;
// Compile-time stub of Sodium's config API (the real one is provided by Sodium at runtime; not shipped).
import net.minecraft.network.chat.Component;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.caffeinemc.mods.sodium.api.config.StorageEventHandler;
import net.caffeinemc.mods.sodium.api.config.option.OptionImpact;
public interface StatefulOptionBuilder<T> extends OptionBuilder {
	StatefulOptionBuilder<T> setName(Component name);
	StatefulOptionBuilder<T> setTooltip(Component tooltip);
	StatefulOptionBuilder<T> setBinding(Consumer<T> save, Supplier<T> load);
	StatefulOptionBuilder<T> setImpact(OptionImpact impact);
	StatefulOptionBuilder<T> setStorageHandler(StorageEventHandler handler);
}
