package xyz.coolsa.biosphere.mixin;

import net.minecraft.world.level.block.RespawnAnchorBlock;
import org.spongepowered.asm.mixin.Mixin;

// 26.1.2: canSetSpawn signature changed to (ServerLevel, BlockPos) and is no longer called
// from useWithoutItem in the same way. Respawn anchor biome behavior needs re-investigation
// against the new EnvironmentAttributeSystem (same system as BedBlock).
@Mixin(RespawnAnchorBlock.class)
public class RespawnAnchorBlockMixin {
}
