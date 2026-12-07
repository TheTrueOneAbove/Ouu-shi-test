package net.caffeinemc.mods.sodium.api.config.structure;
// Compile-time stub of Sodium's config API (the real one is provided by Sodium at runtime; not shipped).
import net.caffeinemc.mods.sodium.api.config.option.ControlValueFormatter;
import net.caffeinemc.mods.sodium.api.config.option.Range;
public interface IntegerOptionBuilder extends StatefulOptionBuilder<Integer> {
	IntegerOptionBuilder setDefaultValue(Integer value);
	IntegerOptionBuilder setRange(Range range);
	IntegerOptionBuilder setValueFormatter(ControlValueFormatter formatter);
}
