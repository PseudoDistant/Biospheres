package xyz.coolsa.biosphere.mixin;

import net.minecraft.world.level.block.BedBlock;
import org.spongepowered.asm.mixin.Mixin;

// 26.1.2: BedBlock now uses EnvironmentAttributeSystem.getValue(BED_RULE, pos) which is
// biome-aware by default — nether biomes already return BedRule.EXPLODES at any position.
// The old redirect on canSetSpawn(Level) is gone; no injection needed.
@Mixin(BedBlock.class)
public class BedBlockMixin {
}
