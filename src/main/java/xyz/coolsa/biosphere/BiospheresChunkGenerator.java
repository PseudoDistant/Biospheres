package xyz.coolsa.biosphere;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.synth.PerlinNoise;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;

public class BiospheresChunkGenerator extends ChunkGenerator {

    protected final long seed;
    protected final int sphereDistance;
    protected final int sphereRadius;
    protected final int oreSphereRadius;
    protected final int lakeRadius;
    protected final int shoreRadius;
    protected final WorldgenRandom chunkRandom;
    protected final PerlinNoise noiseSampler;
    protected final BlockState defaultBlock;
    protected final BlockState defaultNetherBlock;
    protected final BlockState defaultFluid;
    protected final BlockState defaultBridge;
    protected final BlockState defaultEdge;
    protected double generatedSphereHeight;

    public static final MapCodec<BiospheresChunkGenerator> CODEC = RecordCodecBuilder.mapCodec(instance ->
        instance.group(
            BiomeSource.CODEC.fieldOf("biome_source").forGetter(ChunkGenerator::getBiomeSource),
            Codec.LONG.fieldOf("seed").forGetter(gen -> gen.seed),
            Codec.INT.fieldOf("sphere_distance").forGetter(gen -> gen.sphereDistance),
            Codec.INT.fieldOf("sphere_radius").forGetter(gen -> gen.sphereRadius),
            Codec.INT.fieldOf("lake_radius").forGetter(gen -> gen.lakeRadius),
            Codec.INT.fieldOf("shore_radius").forGetter(gen -> gen.shoreRadius)
        ).apply(instance, instance.stable(BiospheresChunkGenerator::new))
    );

    public BiospheresChunkGenerator(BiomeSource biomeSource, long seed, int sphereDistance, int sphereRadius,
            int lakeRadius, int shoreRadius) {
        super(biomeSource);
        this.seed = seed;
        this.sphereDistance = sphereRadius * 4;
        this.sphereRadius = sphereRadius;
        this.oreSphereRadius = 8;
        this.lakeRadius = lakeRadius;
        this.shoreRadius = shoreRadius;
        this.defaultBlock = Blocks.STONE.defaultBlockState();
        this.defaultNetherBlock = Blocks.NETHERRACK.defaultBlockState();
        this.defaultFluid = Blocks.WATER.defaultBlockState();
        this.defaultBridge = Blocks.OAK_PLANKS.defaultBlockState();
        this.defaultEdge = Blocks.OAK_FENCE.defaultBlockState();
        this.chunkRandom = new WorldgenRandom(new LegacyRandomSource(seed));
        this.noiseSampler = PerlinNoise.create(this.chunkRandom, IntStream.rangeClosed(-3, 0));
        this.generatedSphereHeight = this.sphereRadius;
    }

    @Override
    protected MapCodec<? extends ChunkGenerator> codec() {
        return CODEC;
    }

    @Override
    public int getMinY() { return 0; }

    @Override
    public int getSeaLevel() { return 63; }

    @Override
    public int getGenDepth() { return 256; }

    // Returns the jittered sphere center for a given grid cell.
    // Grid cell identity is (gridX, gridZ) — jitter is deterministic from those.
    private BlockPos getSphereCenter(int gridX, int gridZ) {
        long sphereSeed = (long) gridX * 341873128712L ^ (long) gridZ * 132897987541L ^ this.seed;
        WorldgenRandom r = new WorldgenRandom(new LegacyRandomSource(sphereSeed));
        float f = r.nextFloat() % 0.7f - 0.5f;
        int centerY = (int) ((Math.pow(f, 3) + 0.5) * (this.sphereRadius * 2 - this.sphereRadius * 4)) + this.sphereRadius * 2;
        int maxJitter = this.sphereDistance / 4;
        int jitterX = r.nextInt(maxJitter * 2 + 1) - maxJitter;
        int jitterZ = r.nextInt(maxJitter * 2 + 1) - maxJitter;
        return new BlockPos(gridX + jitterX, centerY, gridZ + jitterZ);
    }

    // Checks the 3x3 grid neighbourhood to find whichever jittered sphere center
    // is actually closest to pos in XZ. Required because jitter can make an
    // adjacent cell's sphere closer than the cell pos snaps to.
    public BlockPos getNearestCenterSphere(BlockPos pos) {
        int nearestGridX = (int) Math.round(pos.getX() / (double) this.sphereDistance) * this.sphereDistance;
        int nearestGridZ = (int) Math.round(pos.getZ() / (double) this.sphereDistance) * this.sphereDistance;
        BlockPos nearest = getSphereCenter(nearestGridX, nearestGridZ);
        double nearestDistSq = squaredXZDist(nearest, pos);
        for (int gx = nearestGridX - this.sphereDistance; gx <= nearestGridX + this.sphereDistance; gx += this.sphereDistance) {
            for (int gz = nearestGridZ - this.sphereDistance; gz <= nearestGridZ + this.sphereDistance; gz += this.sphereDistance) {
                if (gx == nearestGridX && gz == nearestGridZ) continue;
                BlockPos candidate = getSphereCenter(gx, gz);
                double distSq = squaredXZDist(candidate, pos);
                if (distSq < nearestDistSq) {
                    nearestDistSq = distSq;
                    nearest = candidate;
                }
            }
        }
        return nearest;
    }

    private static double squaredXZDist(BlockPos a, BlockPos b) {
        double dx = a.getX() - b.getX();
        double dz = a.getZ() - b.getZ();
        return dx * dx + dz * dz;
    }

    // Per-sphere radius derived from a seed independent of position/Y.
    // Snaps centerX/Z back to the grid so jitter doesn't affect the radius seed.
    // Range: sphereRadius/2 .. sphereRadius*1.25  (e.g. 24..60 for default r=48)
    public int getSphereRadius(int centerX, int centerZ) {
        int gridX = (int) Math.round(centerX / (double) this.sphereDistance) * this.sphereDistance;
        int gridZ = (int) Math.round(centerZ / (double) this.sphereDistance) * this.sphereDistance;
        long radiusSeed = (long) gridX * 132897987541L ^ (long) gridZ * 341873128712L ^ this.seed;
        WorldgenRandom r = new WorldgenRandom(new LegacyRandomSource(radiusSeed));
        int minR = this.sphereRadius / 2;
        int maxR = this.sphereRadius; // capped so 2*maxR <= sphereDistance - 2*maxJitter (no overlap)
        return minR + r.nextInt(maxR - minR + 1);
    }

    @Override
    public void buildSurface(WorldGenRegion region, StructureManager structureManager,
            RandomState randomState, ChunkAccess chunk) {
        BlockPos centerPos = getNearestCenterSphere(chunk.getPos().getWorldPosition());
        Holder<Biome> biome = getBiomeSourceAs().getBiomeHolderForSphere(centerPos.getX() / 4, centerPos.getZ() / 4);
        applySurfaceBlocks(chunk, centerPos, biome);
    }

    private void applySurfaceBlocks(ChunkAccess chunk, BlockPos centerPos, Holder<Biome> biome) {
        if (biome.is(BiomeTags.IS_NETHER)) return;

        BlockState topBlock;
        BlockState underBlock;
        boolean addSnow = false;

        if (biome.is(BiomeTags.IS_END)) {
            topBlock = Blocks.END_STONE.defaultBlockState();
            underBlock = Blocks.END_STONE.defaultBlockState();
        } else if (biome.is(BiomeTags.IS_BADLANDS)) {
            topBlock = Blocks.TERRACOTTA.defaultBlockState();
            underBlock = Blocks.TERRACOTTA.defaultBlockState();
        } else if (biome.is(Biomes.MUSHROOM_FIELDS)) {
            topBlock = Blocks.MYCELIUM.defaultBlockState();
            underBlock = Blocks.DIRT.defaultBlockState();
        } else if (biome.is(BiomeTags.IS_BEACH) || biome.is(Biomes.DESERT)) {
            topBlock = Blocks.SAND.defaultBlockState();
            underBlock = Blocks.SANDSTONE.defaultBlockState();
        } else if (biome.value().getBaseTemperature() <= 0.0f) {
            topBlock = Blocks.GRASS_BLOCK.defaultBlockState();
            underBlock = Blocks.DIRT.defaultBlockState();
            addSnow = true;
        } else {
            topBlock = Blocks.GRASS_BLOCK.defaultBlockState();
            underBlock = Blocks.DIRT.defaultBlockState();
        }

        int xBase = chunk.getPos().getMinBlockX();
        int zBase = chunk.getPos().getMinBlockZ();
        int centerR = getSphereRadius(centerPos.getX(), centerPos.getZ());
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                int wx = x + xBase;
                int wz = z + zBase;
                double dx = wx - centerPos.getX();
                double dz = wz - centerPos.getZ();
                if (Math.sqrt(dx * dx + dz * dz) > centerR) continue;

                double sphereHalfHeight = Math.sqrt(centerR * centerR - dx * dx - dz * dz);
                int topY = centerPos.getY() + (int) sphereHalfHeight;
                int bottomY = centerPos.getY() - (int) sphereHalfHeight;

                int surfaceY = -1;
                for (int y = topY; y >= bottomY; y--) {
                    pos.set(wx, y, wz);
                    BlockState s = chunk.getBlockState(pos);
                    if (!s.isAir() && !s.is(Blocks.WATER) && !s.is(Blocks.LAVA)) {
                        surfaceY = y;
                        break;
                    }
                }
                if (surfaceY < 0) continue;

                chunk.setBlockState(pos.set(wx, surfaceY, wz), topBlock, 0);
                for (int d = 1; d <= 3; d++) {
                    int y = surfaceY - d;
                    if (y < bottomY) break;
                    pos.set(wx, y, wz);
                    BlockState s = chunk.getBlockState(pos);
                    if (!s.isAir() && !s.is(Blocks.WATER) && !s.is(Blocks.LAVA)) {
                        chunk.setBlockState(pos, underBlock, 0);
                    }
                }
                if (addSnow && surfaceY + 1 <= topY) {
                    pos.set(wx, surfaceY + 1, wz);
                    if (chunk.getBlockState(pos).isAir()) {
                        chunk.setBlockState(pos, Blocks.SNOW.defaultBlockState(), 0);
                    }
                }
            }
        }
    }

    @Override
    public int getBaseHeight(int x, int z, Heightmap.Types heightmap, LevelHeightAccessor world, RandomState randomState) {
        BlockPos nearestCenter = getNearestCenterSphere(new BlockPos(x, 0, z));
        double dx = nearestCenter.getX() - x;
        double dz = nearestCenter.getZ() - z;
        double dist = Math.sqrt(dx * dx + dz * dz);
        if (dist < getSphereRadius(nearestCenter.getX(), nearestCenter.getZ())) return nearestCenter.getY();
        return world.getMinY();
    }

    @Override
    public NoiseColumn getBaseColumn(int x, int z, LevelHeightAccessor world, RandomState randomState) {
        BlockState[] states = new BlockState[getGenDepth()];
        Arrays.fill(states, Blocks.AIR.defaultBlockState());
        BlockPos center = getNearestCenterSphere(new BlockPos(x, 0, z));
        double dx = center.getX() - x;
        double dz = center.getZ() - z;
        int centerR = getSphereRadius(center.getX(), center.getZ());
        if (Math.sqrt(dx * dx + dz * dz) <= centerR) {
            double sphereHeight = Math.sqrt(centerR * centerR - dx * dx - dz * dz);
            int lo = Math.max(0, center.getY() - (int) sphereHeight);
            int hi = Math.min(getGenDepth() - 1, center.getY() + (int) sphereHeight);
            for (int y = lo; y <= hi; y++) states[y] = defaultBlock;
        }
        return new NoiseColumn(getMinY(), states);
    }

    @Override
    public void addDebugScreenInfo(List<String> info, RandomState randomState, BlockPos pos) {}

    @Override
    public void spawnOriginalMobs(WorldGenRegion region) {}

    @Override
    public void applyCarvers(WorldGenRegion region, long seed, RandomState randomState,
            BiomeManager biomeManager, StructureManager structureManager, ChunkAccess chunk) {}

    @Override
    public CompletableFuture<ChunkAccess> fillFromNoise(Blender blender, RandomState randomState,
            StructureManager structureManager, ChunkAccess chunk) {
        int xPos = chunk.getPos().getMinBlockX();
        int zPos = chunk.getPos().getMinBlockZ();
        BlockPos.MutableBlockPos current = new BlockPos.MutableBlockPos();
        BlockPos centerPos = getNearestCenterSphere(chunk.getPos().getWorldPosition());
        BlockPos oreCenterPos = getNearestOreSphere(chunk.getPos().getWorldPosition());

        int centerR = getSphereRadius(centerPos.getX(), centerPos.getZ());
        Holder<Biome> centerBiome = getBiomeSourceAs().getBiomeHolderForSphere(centerPos.getX() / 4, centerPos.getZ() / 4);
        BlockState fluidBlock = getLakeBlock(centerPos, centerBiome);

        Heightmap oceanHeight = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
        Heightmap worldSurface = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);

        for (BlockPos pos : BlockPos.betweenClosed(xPos, 0, zPos, xPos + 15, 0, zPos + 15)) {
            current.set(pos);
            double dx = pos.getX() - centerPos.getX();
            double dz = pos.getZ() - centerPos.getZ();
            double radialDistance = Math.sqrt(dx * dx + dz * dz);

            double oreDx = pos.getX() - oreCenterPos.getX();
            double oreDz = pos.getZ() - oreCenterPos.getZ();
            double oreRadialDistance = Math.sqrt(oreDx * oreDx + oreDz * oreDz);

            if (radialDistance <= centerR) {
                double noise = this.noiseSampler.getValue(pos.getX() / 8.0, 0, pos.getZ() / 8.0) / 16;
                double sphereHeight = Math.sqrt(centerR * centerR - dx * dx - dz * dz);
                generatedSphereHeight = sphereHeight;

                for (int y = centerPos.getY() - (int) sphereHeight; y <= sphereHeight + centerPos.getY(); y++) {
                    double ldy = y - centerPos.getY();
                    double lakeDistance = Math.sqrt(dx * dx + ldy * ldy + dz * dz);
                    double lakeDistance2d = radialDistance;
                    double noiseTemp = noise + y / (double) centerPos.getY();

                    BlockState blockState = Blocks.AIR.defaultBlockState();
                    if (y * noiseTemp < centerPos.getY()) {
                        blockState = centerBiome.is(BiomeTags.IS_NETHER) ? defaultNetherBlock : defaultBlock;
                    }
                    if ((blockState.equals(defaultBlock) || blockState.equals(defaultNetherBlock))
                            && lakeDistance2d <= this.lakeRadius
                            && !fluidBlock.equals(Blocks.AIR.defaultBlockState())) {
                        if (y >= centerPos.getY()) {
                            blockState = Blocks.AIR.defaultBlockState();
                        } else if (lakeDistance <= this.lakeRadius) {
                            blockState = fluidBlock;
                        }
                    }
                    chunk.setBlockState(current.set(pos.getX(), y, pos.getZ()), blockState, 0);
                    oceanHeight.update(pos.getX() & 0xF, y, pos.getZ() & 0xF, blockState);
                    worldSurface.update(pos.getX() & 0xF, y, pos.getZ() & 0xF, blockState);
                }
            }

            if (oreRadialDistance <= this.oreSphereRadius) {
                double oreSphereHeight = Math.sqrt(this.oreSphereRadius * this.oreSphereRadius
                    - oreDx * oreDx - oreDz * oreDz);
                generatedSphereHeight = oreSphereHeight;
                for (int y = oreCenterPos.getY() - (int) oreSphereHeight; y <= oreSphereHeight + oreCenterPos.getY(); y++) {
                    chunk.setBlockState(current.set(pos.getX(), y, pos.getZ()), randomBlock(), 0);
                }
            }
        }
        return CompletableFuture.completedFuture(chunk);
    }

    private BlockState randomBlock() {
        int rng = this.chunkRandom.nextInt(784);
        if (rng == 1) return Blocks.EMERALD_ORE.defaultBlockState();
        else if (rng <= 3) return Blocks.DIAMOND_ORE.defaultBlockState();
        else if (rng <= 5) return Blocks.LAPIS_ORE.defaultBlockState();
        else if (rng <= 7) return Blocks.REDSTONE_ORE.defaultBlockState();
        else if (rng <= 10) return Blocks.GOLD_ORE.defaultBlockState();
        else if (rng <= 16) return Blocks.IRON_ORE.defaultBlockState();
        else return defaultBlock;
    }

    public BlockPos getNearestOreSphere(BlockPos pos) {
        int centerX = (int) Math.round(pos.getX() / (double) this.sphereDistance - 0.5) * this.sphereDistance;
        int centerZ = (int) Math.round(pos.getZ() / (double) this.sphereDistance - 0.5) * this.sphereDistance;
        long sphereSeed = (long) centerX * 341873128712L ^ (long) centerZ * 132897987541L ^ this.seed;
        WorldgenRandom r = new WorldgenRandom(new LegacyRandomSource(sphereSeed));
        int centerY = r.nextInt(256 - this.oreSphereRadius * 4) + this.oreSphereRadius * 2;
        return new BlockPos(centerX + this.sphereDistance / 2, centerY, centerZ + this.sphereDistance / 2);
    }

    public BlockState getLakeBlock(BlockPos center, Holder<Biome> biome) {
        long sphereSeed = (long) center.getX() * 341873128712L ^ (long) center.getZ() * 132897987541L ^ this.seed;
        WorldgenRandom r = new WorldgenRandom(new LegacyRandomSource(sphereSeed));
        int rng = r.nextInt(10);
        if (biome.is(BiomeTags.IS_NETHER)) {
            return rng >= 2 && rng <= 8 ? Blocks.LAVA.defaultBlockState() : rng == 9 ? Blocks.LAVA.defaultBlockState() : Blocks.NETHERRACK.defaultBlockState();
        }
        if (rng >= 2 && rng <= 8) return defaultFluid;
        if (rng == 9) return Blocks.LAVA.defaultBlockState();
        return Blocks.STONE.defaultBlockState();
    }

    @Override
    public void applyBiomeDecoration(WorldGenLevel level, ChunkAccess chunk, StructureManager structureManager) {
        BlockPos chunkCenter = new BlockPos(chunk.getPos().getMinBlockX(), 0, chunk.getPos().getMinBlockZ());
        super.applyBiomeDecoration(level, chunk, structureManager);
        finishBiospheres(level, chunkCenter);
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

    public void finishBiospheres(WorldGenLevel region, BlockPos chunkCenter) {
        BlockPos.MutableBlockPos current = new BlockPos.MutableBlockPos();
        BlockPos centerPos = getNearestCenterSphere(chunkCenter);
        int centerR = getSphereRadius(centerPos.getX(), centerPos.getZ());
        Holder<Biome> centerBiome = getBiomeSourceAs().getBiomeHolderForSphere(centerPos.getX() / 4, centerPos.getZ() / 4);

        for (BlockPos pos : BlockPos.betweenClosed(
                chunkCenter.getX() - 7, 0, chunkCenter.getZ() - 7,
                chunkCenter.getX() + 8, 0, chunkCenter.getZ() + 8)) {
            current.set(pos);
            double dx = centerPos.getX() - pos.getX();
            double dz = centerPos.getZ() - pos.getZ();
            double radialDistance = Math.sqrt(dx * dx + dz * dz);
            double sphereHeight = Math.sqrt(Math.max(0, centerR * centerR - dx * dx - dz * dz));

            if (radialDistance <= centerR + 16) {
                for (int y = centerPos.getY() - (int) sphereHeight; y <= sphereHeight + centerPos.getY(); y++) {
                    double dy = centerPos.getY() - y;
                    double newRadialDistance = Math.sqrt(dx * dx + dy * dy + dz * dz);
                    if (newRadialDistance <= centerR - 1) continue;

                    double noise = this.noiseSampler.getValue(pos.getX() / 8.0, 0, pos.getZ() / 8.0) / 8;
                    double noiseTemp = noise + y / (double) centerPos.getY();
                    BlockState blockState;
                    if (y * noiseTemp >= centerPos.getY()) {
                        if (centerBiome.is(BiomeTags.IS_DEEP_OCEAN)) {
                            blockState = Blocks.TINTED_GLASS.defaultBlockState();
                        } else if (centerBiome.is(BiomeTags.IS_NETHER)) {
                            blockState = Blocks.RED_STAINED_GLASS.defaultBlockState();
                        } else {
                            blockState = Blocks.GLASS.defaultBlockState();
                        }
                    } else {
                        blockState = centerBiome.is(BiomeTags.IS_NETHER) ? defaultNetherBlock : defaultBlock;
                    }
                    region.setBlock(current.set(pos.getX(), y, pos.getZ()), blockState, 2);
                }

                double largerR = centerR + 16.0;
                double largerHeight = Math.sqrt(Math.max(0, largerR * largerR - dx * dx - dz * dz));
                for (int y = 0; y <= largerHeight + centerPos.getY(); y++) {
                    double dy = centerPos.getY() - y;
                    if (Math.sqrt(dx * dx + dy * dy + dz * dz) >= centerR) {
                        region.setBlock(current.set(pos.getX(), y, pos.getZ()), Blocks.AIR.defaultBlockState(), 2);
                    }
                }
            }

            if (pos.getX() == centerPos.getX() && pos.getZ() == centerPos.getZ()) {
                BlockState topGlass = centerBiome.is(BiomeTags.IS_DEEP_OCEAN) ? Blocks.TINTED_GLASS.defaultBlockState()
                    : centerBiome.is(BiomeTags.IS_NETHER) ? Blocks.RED_STAINED_GLASS.defaultBlockState()
                    : Blocks.GLASS.defaultBlockState();
                region.setBlock(current.set(centerPos.getX(), centerPos.getY() + centerR - 1, centerPos.getZ()), topGlass, 2);
            }

            makeBridges(pos, centerPos, getClosestSpheres(centerPos), region, current);
        }
    }

    // Bridge math: Y slope is interpolated over the bridge span (existing).
    // Lateral (XZ) offset between sphere centers is also interpolated linearly
    // so the bridge corridor tracks from centerPos's axis to nesw[i]'s axis.
    // t = progress along bridge [0=source edge, 1=neighbor edge]
    // bridgeZ (X-axis bridges) or bridgeX (Z-axis bridges) = interpolated lateral center
    public void makeBridges(BlockPos pos, BlockPos centerPos, BlockPos[] nesw, WorldGenLevel region,
            BlockPos.MutableBlockPos current) {
        double dx = centerPos.getX() - pos.getX();
        double dz = centerPos.getZ() - pos.getZ();
        double radialDistance = Math.sqrt(dx * dx + dz * dz);
        int centerR = getSphereRadius(centerPos.getX(), centerPos.getZ());

        if (radialDistance <= centerR - 2) return;

        for (int i = 0; i < 4; i++) {
            int neighborR = getSphereRadius(nesw[i].getX(), nesw[i].getZ());
            double heightDiff = nesw[i].getY() - centerPos.getY();

            switch (i) {
                case 0: { // +X bridge
                    double span = nesw[i].getX() - centerPos.getX() - centerR - neighborR;
                    if (span <= 0 || pos.getX() <= centerPos.getX()) break;
                    double t = Math.max(0, Math.min(1, (pos.getX() - (centerPos.getX() + centerR)) / span));
                    int bridgeZ = (int)(centerPos.getZ() + t * (nesw[i].getZ() - centerPos.getZ()));
                    if (Math.abs(pos.getZ() - bridgeZ) > 2) break;
                    double cp = centerPos.getX() - pos.getX() + centerR;
                    int bridgeY = (int)(heightDiff / -span * cp + centerPos.getY());
                    fillBridgeSlice(pos.getX(), bridgeY, pos.getZ(), bridgeZ, region, current, true);
                    break;
                }
                case 1: { // -X bridge
                    double span = centerPos.getX() - nesw[i].getX() - centerR - neighborR;
                    if (span <= 0 || pos.getX() >= centerPos.getX()) break;
                    double t = Math.max(0, Math.min(1, ((centerPos.getX() - centerR) - pos.getX()) / span));
                    int bridgeZ = (int)(centerPos.getZ() + t * (nesw[i].getZ() - centerPos.getZ()));
                    if (Math.abs(pos.getZ() - bridgeZ) > 2) break;
                    double cp = centerPos.getX() - pos.getX() - centerR;
                    int bridgeY = (int)(heightDiff / span * cp + centerPos.getY());
                    fillBridgeSlice(pos.getX(), bridgeY, pos.getZ(), bridgeZ, region, current, true);
                    break;
                }
                case 2: { // +Z bridge
                    double span = nesw[i].getZ() - centerPos.getZ() - centerR - neighborR;
                    if (span <= 0 || pos.getZ() <= centerPos.getZ()) break;
                    double t = Math.max(0, Math.min(1, (pos.getZ() - (centerPos.getZ() + centerR)) / span));
                    int bridgeX = (int)(centerPos.getX() + t * (nesw[i].getX() - centerPos.getX()));
                    if (Math.abs(pos.getX() - bridgeX) > 2) break;
                    double cp = centerPos.getZ() - pos.getZ() + centerR;
                    int bridgeY = (int)(heightDiff / -span * cp + centerPos.getY());
                    fillBridgeSlice(pos.getX(), bridgeY, pos.getZ(), bridgeX, region, current, false);
                    break;
                }
                case 3: { // -Z bridge
                    double span = centerPos.getZ() - nesw[i].getZ() - centerR - neighborR;
                    if (span <= 0 || pos.getZ() >= centerPos.getZ()) break;
                    double t = Math.max(0, Math.min(1, ((centerPos.getZ() - centerR) - pos.getZ()) / span));
                    int bridgeX = (int)(centerPos.getX() + t * (nesw[i].getX() - centerPos.getX()));
                    if (Math.abs(pos.getX() - bridgeX) > 2) break;
                    double cp = centerPos.getZ() - pos.getZ() - centerR;
                    int bridgeY = (int)(heightDiff / span * cp + centerPos.getY());
                    fillBridgeSlice(pos.getX(), bridgeY, pos.getZ(), bridgeX, region, current, false);
                    break;
                }
            }
        }
    }

    // lateralCenter: interpolated Z (X-axis bridges) or X (Z-axis bridges) of the bridge centerline at this slice.
    public void fillBridgeSlice(int x, int y, int z, int lateralCenter, WorldGenLevel region,
            BlockPos.MutableBlockPos current, boolean isOnXAxis) {
        region.setBlock(current.set(x, y - 1, z), defaultBridge, 2);
        region.setBlock(current.set(x, y,     z), Blocks.AIR.defaultBlockState(), 2);
        region.setBlock(current.set(x, y + 1, z), Blocks.AIR.defaultBlockState(), 2);
        if (isOnXAxis) {
            region.setBlock(current.set(x, y, lateralCenter + 2), defaultEdge, 2);
            region.setBlock(current.set(x, y, lateralCenter - 2), defaultEdge, 2);
        } else {
            region.setBlock(current.set(lateralCenter + 2, y, z), defaultEdge, 2);
            region.setBlock(current.set(lateralCenter - 2, y, z), defaultEdge, 2);
        }
        region.setBlock(current.set(x, y + 2, z), Blocks.AIR.defaultBlockState(), 2);
        region.setBlock(current.set(x, y + 3, z), Blocks.AIR.defaultBlockState(), 2);
    }

    private BiospheresBiomeSource getBiomeSourceAs() {
        return (BiospheresBiomeSource) getBiomeSource();
    }
}
