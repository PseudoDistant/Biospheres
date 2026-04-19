package xyz.coolsa.biosphere;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;

public class OverworldBiosphereGen extends NoiseBasedChunkGenerator {

    private final boolean generateBridges = true;

    protected final long seed;
    protected final Holder<NoiseGeneratorSettings> settings;
    protected final int sphereDistance = 175;
    protected final double sphereRadiusMax;
    protected final double sphereRadiusMin;
    protected final BlockState defaultBridge = Blocks.OAK_PLANKS.defaultBlockState();
    protected final BlockState defaultEdge = Blocks.OAK_FENCE.defaultBlockState();

    public static final MapCodec<OverworldBiosphereGen> CODEC = RecordCodecBuilder.mapCodec(instance ->
        instance.group(
            BiomeSource.CODEC.fieldOf("biome_source").forGetter(NoiseBasedChunkGenerator::getBiomeSource),
            Codec.LONG.fieldOf("seed").forGetter(gen -> gen.seed),
            NoiseGeneratorSettings.CODEC.fieldOf("settings").forGetter(gen -> gen.settings)
        ).apply(instance, instance.stable(OverworldBiosphereGen::new))
    );

    public OverworldBiosphereGen(BiomeSource biomeSource, long seed, Holder<NoiseGeneratorSettings> settings) {
        super(biomeSource, settings);
        this.seed = seed;
        this.settings = settings;
        this.sphereRadiusMax = Biospheres.bsconfig.sphereRadius * 1.5625;
        this.sphereRadiusMin = Biospheres.bsconfig.sphereRadius / 4.8;
    }

    @Override
    protected MapCodec<? extends NoiseBasedChunkGenerator> codec() {
        return CODEC;
    }

    private WorldgenRandom sphereRandom(int centerX, int centerZ) {
        long sphereSeed = (long) centerX * 341873128712L ^ (long) centerZ * 132897987541L ^ this.seed;
        return new WorldgenRandom(new LegacyRandomSource(sphereSeed));
    }

    private double getSphereRadius(int centerX, int centerZ) {
        if (centerX == 0 && centerZ == 0) return sphereRadiusMax;
        return sphereRandom(centerX, centerZ).nextInt((int)(sphereRadiusMax - sphereRadiusMin)) + sphereRadiusMin;
    }

    @Override
    public void buildSurface(WorldGenRegion region, StructureManager structureManager, RandomState randomState, ChunkAccess chunk) {
        super.buildSurface(region, structureManager, randomState, chunk);
        int xPos = chunk.getPos().getMinBlockX();
        int zPos = chunk.getPos().getMinBlockZ();
        BlockPos centerPos = getNearestCenterSphere(chunk.getPos().getWorldPosition());
        BlockPos.MutableBlockPos current = new BlockPos.MutableBlockPos();

        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                carveSphere(chunk, centerPos, x + xPos, z + zPos);
                for (int y = getMinY(); y < getMinY() + 5; y++) {
                    current.set(x + xPos, y, z + zPos);
                    if (chunk.getBlockState(current) == Blocks.BEDROCK.defaultBlockState()) {
                        chunk.setBlockState(current, Blocks.AIR.defaultBlockState(), 0);
                    }
                }
            }
        }
    }

    private void carveSphere(ChunkAccess chunk, BlockPos centerPos, int x, int z) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        double sphereRadius = getSphereRadius(centerPos.getX(), centerPos.getZ());

        for (int y = getMinY(); y < getGenDepth() + getMinY(); y++) {
            pos.set(x, y, z);
            double dx = pos.getX() - centerPos.getX();
            double dz = pos.getZ() - centerPos.getZ();
            double radialDistance = Math.sqrt(dx * dx + dz * dz);

            if (radialDistance <= sphereRadius) {
                double sphereHeight = Math.sqrt(sphereRadius * sphereRadius - dx * dx - dz * dz);
                if (pos.getY() > centerPos.getY() + (int) sphereHeight
                        || pos.getY() < centerPos.getY() - (int) sphereHeight) {
                    setBlockSafe(null, chunk, pos, Blocks.AIR.defaultBlockState());
                }
            } else {
                setBlockSafe(null, chunk, pos, Blocks.AIR.defaultBlockState());
            }
        }
    }

    @Override
    public void applyBiomeDecoration(WorldGenLevel level, ChunkAccess chunk, StructureManager structureManager) {
        super.applyBiomeDecoration(level, chunk, structureManager);
        BlockPos chunkCenter = new BlockPos(chunk.getPos().getMinBlockX(), 0, chunk.getPos().getMinBlockZ());
        BlockPos.MutableBlockPos current = new BlockPos.MutableBlockPos();
        BlockPos centerPos = getNearestCenterSphere(chunkCenter);
        double sphereRadius = getSphereRadius(centerPos.getX(), centerPos.getZ());

        for (BlockPos pos : BlockPos.betweenClosed(
                chunkCenter.getX() - 7, 0, chunkCenter.getZ() - 7,
                chunkCenter.getX() + 8, 0, chunkCenter.getZ() + 8)) {
            current.set(pos);
            double dx = pos.getX() - centerPos.getX();
            double dz = pos.getZ() - centerPos.getZ();
            double radialDistance = Math.sqrt(dx * dx + dz * dz);

            if (radialDistance <= sphereRadius) {
                double sphereHeight = Math.sqrt(sphereRadius * sphereRadius - dx * dx - dz * dz);
                for (int y = centerPos.getY() - (int) sphereHeight; y <= sphereHeight + centerPos.getY(); y++) {
                    double dy = centerPos.getY() - y;
                    double newRadialDistance = Math.sqrt(dx * dx + dy * dy + dz * dz);
                    if (newRadialDistance <= sphereRadius - 1) continue;
                    current.set(pos.getX(), y, pos.getZ());
                    level.setBlock(current, getBorderBlockState(null, level, pos, current), 2);
                }
            }

            if (generateBridges) {
                doBridgeGeneration(pos, centerPos, level, null, 7, true);
            }
        }
    }

    private BlockState getBorderBlockState(ChunkAccess chunk, WorldGenLevel region, BlockPos centerPos, BlockPos pos) {
        long positionSeed = (long) pos.getX() * 341873128712L ^ (long) pos.getZ() * 132897987541L
            ^ (long) pos.getY() * 4231166L ^ this.seed;
        WorldgenRandom r = new WorldgenRandom(new LegacyRandomSource(positionSeed));
        int rng = r.nextInt(100);

        BlockState currentBlockState = (chunk == null)
            ? region.getBlockState(pos)
            : chunk.getBlockState(pos);

        if (currentBlockState == Blocks.AIR.defaultBlockState()) {
            if (pos.getY() < getSeaLevel()) {
                return rng <= 1 ? Blocks.GLOWSTONE.defaultBlockState() : Blocks.TINTED_GLASS.defaultBlockState();
            } else {
                return switch (rng) {
                    case 0 -> Blocks.WHITE_STAINED_GLASS.defaultBlockState();
                    case 1, 2 -> Blocks.LIGHT_GRAY_STAINED_GLASS.defaultBlockState();
                    case 3, 4 -> Blocks.LIGHT_BLUE_STAINED_GLASS.defaultBlockState();
                    default -> Blocks.GLASS.defaultBlockState();
                };
            }
        } else if (currentBlockState == Blocks.WATER.defaultBlockState()) {
            return Blocks.BLUE_STAINED_GLASS.defaultBlockState();
        } else if (currentBlockState == Blocks.LAVA.defaultBlockState()) {
            return Blocks.MAGMA_BLOCK.defaultBlockState();
        } else {
            return rng <= 4 ? Blocks.CRYING_OBSIDIAN.defaultBlockState() : Blocks.OBSIDIAN.defaultBlockState();
        }
    }

    private void doBridgeGeneration(BlockPos pos, BlockPos centerPos, WorldGenLevel region, ChunkAccess chunk,
            int bridgeWidth, boolean asStructures) {
        if (!asStructures) {
            setBlockSafe(region, chunk, pos, Blocks.AIR.defaultBlockState());
            return;
        }

        BlockPos[] nesw = getClosestSpheres(centerPos);
        double dx = pos.getX() - centerPos.getX();
        double dz = pos.getZ() - centerPos.getZ();
        double radialDistance = Math.sqrt(dx * dx + dz * dz);
        double centerRadius = getSphereRadius(centerPos.getX(), centerPos.getZ());

        for (int i = 0; i < 4; i++) {
            if (radialDistance > centerRadius - 2) {
                double slope = nesw[i].getY() - centerPos.getY();
                double neighborRadius = getSphereRadius(nesw[i].getX(), nesw[i].getZ());
                double var = 0;
                switch (i) {
                    case 0:
                        slope /= (centerPos.getX() + centerRadius) - (nesw[i].getX() - neighborRadius) - 2;
                        var = centerPos.getX() - pos.getX() + centerRadius;
                        if (pos.getZ() <= centerPos.getZ() + 2 && pos.getZ() >= centerPos.getZ() - 2 && pos.getX() > centerPos.getX())
                            fillBridgeSlice(new BlockPos(pos.getX(), (int)(slope * var + centerPos.getY()), pos.getZ()), centerPos, region, new BlockPos.MutableBlockPos(pos.getX(), pos.getY(), pos.getZ()), true);
                        break;
                    case 1:
                        slope /= (centerPos.getX() - centerRadius) - (nesw[i].getX() + neighborRadius) - 2;
                        var = centerPos.getX() - pos.getX() - centerRadius;
                        if (pos.getZ() <= centerPos.getZ() + 2 && pos.getZ() >= centerPos.getZ() - 2 && pos.getX() < centerPos.getX())
                            fillBridgeSlice(new BlockPos(pos.getX(), (int)(slope * var + centerPos.getY()), pos.getZ()), centerPos, region, new BlockPos.MutableBlockPos(pos.getX(), pos.getY(), pos.getZ()), true);
                        break;
                    case 2:
                        slope /= (centerPos.getZ() + centerRadius) - (nesw[i].getZ() - neighborRadius) - 2;
                        var = centerPos.getZ() - pos.getZ() + centerRadius;
                        if (pos.getX() <= centerPos.getX() + 2 && pos.getX() >= centerPos.getX() - 2 && pos.getZ() > centerPos.getZ())
                            fillBridgeSlice(new BlockPos(pos.getX(), (int)(slope * var + centerPos.getY()), pos.getZ()), centerPos, region, new BlockPos.MutableBlockPos(pos.getX(), pos.getY(), pos.getZ()), false);
                        break;
                    case 3:
                        slope /= (centerPos.getZ() - centerRadius) - (nesw[i].getZ() + neighborRadius) - 2;
                        var = centerPos.getZ() - pos.getZ() - centerRadius;
                        if (pos.getX() <= centerPos.getX() + 2 && pos.getX() >= centerPos.getX() - 2 && pos.getZ() < centerPos.getZ())
                            fillBridgeSlice(new BlockPos(pos.getX(), (int)(slope * var + centerPos.getY()), pos.getZ()), centerPos, region, new BlockPos.MutableBlockPos(pos.getX(), pos.getY(), pos.getZ()), false);
                        break;
                }
            }
        }
    }

    public void fillBridgeSlice(BlockPos pos, BlockPos centerPos, WorldGenLevel region,
            BlockPos.MutableBlockPos current, boolean isOnXAxis) {
        int x = pos.getX(), y = pos.getY(), z = pos.getZ();
        int cx = centerPos.getX(), cz = centerPos.getZ();
        setBlockSafe(region, null, current.set(x, y - 1, z), defaultBridge);
        setBlockSafe(region, null, current.set(x, y,     z), Blocks.AIR.defaultBlockState());
        setBlockSafe(region, null, current.set(x, y + 1, z), Blocks.AIR.defaultBlockState());
        if (isOnXAxis) {
            setBlockSafe(region, null, current.set(x, y, cz + 2), defaultEdge);
            setBlockSafe(region, null, current.set(x, y, cz - 2), defaultEdge);
        } else {
            setBlockSafe(region, null, current.set(cx + 2, y, z), defaultEdge);
            setBlockSafe(region, null, current.set(cx - 2, y, z), defaultEdge);
        }
        setBlockSafe(region, null, current.set(x, y + 2, z), Blocks.AIR.defaultBlockState());
        setBlockSafe(region, null, current.set(x, y + 3, z), Blocks.AIR.defaultBlockState());
    }

    private boolean setBlockSafe(WorldGenLevel region, ChunkAccess chunk, BlockPos pos, BlockState state) {
        if (pos.getY() > getMinY() && pos.getY() < getGenDepth() + getMinY() - 1) {
            if (region == null) {
                if (chunk.getBlockState(pos) != state) chunk.setBlockState(pos, state, 0);
            } else {
                if (region.getBlockState(pos) != state) region.setBlock(pos, state, 2);
            }
            return true;
        }
        return false;
    }

    public BlockPos[] getClosestSpheres(BlockPos centerPos) {
        BlockPos[] nesw = new BlockPos[4];
        for (int i = 0; i < 4; i++) {
            int xMod = centerPos.getX() + (i / 2 < 1 ? (int) Math.round(Math.pow(-1, i) * this.sphereDistance) : 0);
            int zMod = centerPos.getZ() + (i / 2 >= 1 ? (int) Math.round(Math.pow(-1, i) * this.sphereDistance) : 0);
            nesw[i] = getNearestCenterSphere(new BlockPos(xMod, 0, zMod));
        }
        return nesw;
    }

    public BlockPos getNearestCenterSphere(BlockPos pos) {
        int centerX = (int) Math.round(pos.getX() / (double) this.sphereDistance) * this.sphereDistance;
        int centerZ = (int) Math.round(pos.getZ() / (double) this.sphereDistance) * this.sphereDistance;
        int centerY = getSeaLevel();

        if (centerX != 0 || centerZ != 0) {
            WorldgenRandom r = sphereRandom(centerX, centerZ);
            double sphereRadius = getSphereRadius(centerX, centerZ);
            double upperbound = getGenDepth() * 3.0 / 4.0 - sphereRadius;
            double lowerbound = getMinY() + sphereRadius;
            double sealevel = (upperbound - lowerbound) / 2;
            double range = Math.min(sealevel - lowerbound, upperbound - sealevel);
            double gauss = Math.max(-3, Math.min(3, r.nextGaussian()));
            centerY = (int)((gauss - 0.5) * range / 3 + sealevel);
        }
        return new BlockPos(centerX, centerY, centerZ);
    }
}
