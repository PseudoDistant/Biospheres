package xyz.coolsa.biosphere;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.WorldGenLevel;

public class ChunkScanner {
    public BlockPos pos0;
    public BlockPos pos1;
    public BlockPos pos2;
    public BlockPos pos3;

    public ChunkScanner(ChunkAccess chunk) {
        int minX = chunk.getPos().getMinBlockX();
        int minZ = chunk.getPos().getMinBlockZ();
        pos0 = new BlockPos(minX,      0, minZ);
        pos1 = new BlockPos(minX,      0, minZ + 15);
        pos2 = new BlockPos(minX + 15, 0, minZ);
        pos3 = new BlockPos(minX + 15, 0, minZ + 15);
    }

    public boolean scanForBiomeTag(WorldGenLevel region, BlockPos chunkCenter, TagKey<Biome> tag) {
        return region.getBiome(pos0).is(tag)
            || region.getBiome(pos1).is(tag)
            || region.getBiome(pos2).is(tag)
            || region.getBiome(pos3).is(tag)
            || region.getBiome(chunkCenter).is(tag);
    }
}
