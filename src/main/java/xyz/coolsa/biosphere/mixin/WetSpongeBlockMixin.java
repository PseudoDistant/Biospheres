package xyz.coolsa.biosphere.mixin;

import net.minecraft.world.level.block.WetSpongeBlock;
import org.spongepowered.asm.mixin.Mixin;

// DimensionType.ultraWarm() was removed in 26.1.1. Biome-based sponge drying
// behaviour needs re-investigation against the new block event system.
@Mixin(WetSpongeBlock.class)
public class WetSpongeBlockMixin {
}
