package xyz.coolsa.biosphere;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.Blocks;

public abstract class BiosphereBiomesFluidMethodImGoodAtNames {
    public static int significantlyBetterLavaFlowSpeedGetter(LevelReader world, BlockPos pos, BlockState blockState) {
        if (blockState.getBlock() == Blocks.LAVA) {
            return world.getBiome(pos).is(BiomeTags.IS_NETHER) ? 10 : 30;
        } else {
            return 5;
        }
    }
}
