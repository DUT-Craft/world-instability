package com.stellezetex.worldinstability.mixin;

import com.mojang.math.Transformation;
import net.minecraft.world.entity.Display;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Exposes the two private Display setters needed to style temporary glow markers.
 */
@Mixin(Display.class)
public interface DisplayAccessor {
	@Invoker("setGlowColorOverride")
	void worldinstability$setGlowColorOverride(int color);

	@Invoker("setTransformation")
	void worldinstability$setTransformation(Transformation transformation);
}
