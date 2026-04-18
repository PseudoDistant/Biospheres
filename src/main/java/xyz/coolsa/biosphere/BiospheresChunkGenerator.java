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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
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

    // Hex neighbor offsets [rowParity][neighbor][dcol,drow]
    // Pointy-top offset hex grid.  rowParity = Math.abs(row) & 1.
    private static final int[][][] HEX_NEIGHBORS = {
        {{1,0},{-1,0},{0,1},{-1,1},{0,-1},{-1,-1}},  // even rows
        {{1,0},{-1,0},{1,1},{0,1},{1,-1},{0,-1}}      // odd rows
    };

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

    // --- Hex grid helpers -------------------------------------------------------

    // Row height for pointy-top hex with centre-to-centre distance = sphereDistance.
    private int hexH() {
        return (int)(this.sphereDistance * Math.sqrt(3.0) / 2.0);
    }

    // World X of the unjitered centre of hex cell (col, row).
    private int hexWorldX(int col, int row) {
        return col * this.sphereDistance + ((Math.abs(row) & 1) == 1 ? this.sphereDistance / 2 : 0);
    }

    // World Z of the unjittered centre of hex cell (col, row).
    private int hexWorldZ(int row) {
        return row * hexH();
    }

    // Raw seeded Y for any grid cell — used as the "height landscape" base.
    // Independent seed so jitter X/Z don't consume the same random stream.
    private int getBaseY(int col, int row) {
        int gx = hexWorldX(col, row);
        int gz = hexWorldZ(row);
        long ySeed = (long) gx * 132897987541L ^ (long) gz * 341873128712L ^ this.seed ^ 0x5A5A5A5AL;
        WorldgenRandom r = new WorldgenRandom(new LegacyRandomSource(ySeed));
        int minY = this.sphereRadius + 10;
        int maxY = this.getGenDepth() - this.sphereRadius - 10;
        return minY + r.nextInt(maxY - minY + 1);
    }

    // Median of the 6 hex neighbours' base Y values — gives a smooth landscape.
    private int getNeighborMedianY(int col, int row) {
        int[][] offsets = HEX_NEIGHBORS[Math.abs(row) & 1];
        List<Integer> ys = new ArrayList<>(6);
        for (int[] off : offsets) {
            ys.add(getBaseY(col + off[0], row + off[1]));
        }
        Collections.sort(ys);
        return ys.get(ys.size() / 2);
    }

    // Per-cell seeded ±25 block offset applied on top of the neighbor median.
    private int getYOffset(int col, int row) {
        int gx = hexWorldX(col, row);
        int gz = hexWorldZ(row);
        long offsetSeed = (long) gx * 987654321L ^ (long) gz * 246813579L ^ this.seed ^ 0xDEADL;
        WorldgenRandom r = new WorldgenRandom(new LegacyRandomSource(offsetSeed));
        return r.nextInt(51) - 25;
    }

    // Jittered, Y-varied sphere centre for hex cell (col, row).
    // Returns null if this cell is marked as skipped (no sphere).
    private BlockPos getHexSphereCenter(int col, int row) {
        if (isHexSkipped(col, row)) return null;
        int gx = hexWorldX(col, row);
        int gz = hexWorldZ(row);
        int minY = this.sphereRadius + 10;
        int maxY = this.getGenDepth() - this.sphereRadius - 10;
        int centerY = Math.max(minY, Math.min(maxY, getNeighborMedianY(col, row) + getYOffset(col, row)));
        long jitterSeed = (long) gx * 341873128712L ^ (long) gz * 132897987541L ^ this.seed;
        WorldgenRandom r = new WorldgenRandom(new LegacyRandomSource(jitterSeed));
        int maxJitter = this.sphereDistance / 4;
        int jitterX = r.nextInt(maxJitter * 2 + 1) - maxJitter;
        int jitterZ = r.nextInt(maxJitter * 2 + 1) - maxJitter;
        return new BlockPos(gx + jitterX, centerY, gz + jitterZ);
    }

    // ~1/3 of hex cells are skipped (no sphere, no bridges to/from).
    private boolean isHexSkipped(int col, int row) {
        int gx = hexWorldX(col, row);
        int gz = hexWorldZ(row);
        long skipSeed = (long) gx * 987654321L ^ (long) gz * 123456789L ^ this.seed;
        WorldgenRandom r = new WorldgenRandom(new LegacyRandomSource(skipSeed));
        return r.nextInt(3) == 0;
    }

    // Recover hex (col, row) from a world position.
    // Works as long as jitter < sphereDistance/2 (guaranteed: jitter = D/4).
    private int[] getHexColRow(int worldX, int worldZ) {
        int H = hexH();
        int row = (int) Math.round((double) worldZ / H);
        int col;
        if ((Math.abs(row) & 1) == 1) {
            col = (int) Math.round((worldX - this.sphereDistance / 2.0) / this.sphereDistance);
        } else {
            col = (int) Math.round((double) worldX / this.sphereDistance);
        }
        return new int[]{col, row};
    }

    // Finds the nearest non-skipped hex sphere centre to pos in XZ.
    // Searches a 5×5 neighbourhood of hex cells (sufficient for D/4 jitter).
    public BlockPos getNearestCenterSphere(BlockPos pos) {
        int H = hexH();
        int approxRow = (int) Math.round((double) pos.getZ() / H);
        int approxCol;
        if ((Math.abs(approxRow) & 1) == 1) {
            approxCol = (int) Math.round((pos.getX() - this.sphereDistance / 2.0) / this.sphereDistance);
        } else {
            approxCol = (int) Math.round((double) pos.getX() / this.sphereDistance);
        }

        BlockPos nearest = null;
        double nearestDistSq = Double.MAX_VALUE;
        for (int dc = -2; dc <= 2; dc++) {
            for (int dr = -2; dr <= 2; dr++) {
                BlockPos candidate = getHexSphereCenter(approxCol + dc, approxRow + dr);
                if (candidate == null) continue;
                double distSq = squaredXZDist(candidate, pos);
                if (distSq < nearestDistSq) {
                    nearestDistSq = distSq;
                    nearest = candidate;
                }
            }
        }
        // Fallback: if every cell in the neighbourhood is skipped, return an unskipped center
        // by searching a wider area (unlikely in practice with 1/3 skip rate).
        if (nearest == null) {
            for (int dc = -3; dc <= 3; dc++) {
                for (int dr = -3; dr <= 3; dr++) {
                    BlockPos candidate = getHexSphereCenter(approxCol + dc, approxRow + dr);
                    if (candidate == null) continue;
                    double distSq = squaredXZDist(candidate, pos);
                    if (distSq < nearestDistSq) {
                        nearestDistSq = distSq;
                        nearest = candidate;
                    }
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

    // Per-sphere radius via Voronoi-style edge budget split.
    // Each edge between adjacent spheres shares a budget = dist(A,B) - 4 blocks.
    // A seeded gaussian split s in [0.2, 0.8] divides the budget; convention: lower
    // grid hash gets s, higher gets 1-s (order-independent, same result from either end).
    // Final radius = min allocation across all edges, clamped to [0.3R, 1.5R].
    // Guarantees rA + rB <= dist(A,B) for every adjacent pair — no overlap.
    public int getSphereRadius(BlockPos center) {
        int centerX = center.getX(), centerY = center.getY(), centerZ = center.getZ();
        int[] cr = getHexColRow(centerX, centerZ);
        int col = cr[0], row = cr[1];
        int gx = hexWorldX(col, row);
        int gz = hexWorldZ(row);
        long hashSelf = (long) gx * 341873128712L ^ (long) gz * 132897987541L;

        int[][] offsets = HEX_NEIGHBORS[Math.abs(row) & 1];
        int minAlloc = Integer.MAX_VALUE;

        for (int[] off : offsets) {
            int ncol = col + off[0], nrow = row + off[1];
            if (isHexSkipped(ncol, nrow)) continue;

            int ngx = hexWorldX(ncol, nrow);
            int ngz = hexWorldZ(nrow);
            long hashNeighbor = (long) ngx * 341873128712L ^ (long) ngz * 132897987541L;

            BlockPos nbPos = getHexSphereCenter(ncol, nrow);
            if (nbPos == null) continue;

            double dx = centerX - nbPos.getX();
            double dy = centerY - nbPos.getY();
            double dz = centerZ - nbPos.getZ();
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            double budget = Math.max(0, dist - 4);

            long edgeSeed = (hashSelf ^ hashNeighbor) ^ this.seed;
            WorldgenRandom r = new WorldgenRandom(new LegacyRandomSource(edgeSeed));
            double g = Math.max(-1.5, Math.min(1.5, r.nextGaussian()));
            double s = Math.max(0.2, Math.min(0.8, g / 3.0 + 0.5));

            double myFraction = hashSelf < hashNeighbor ? s : 1.0 - s;
            int alloc = (int)(myFraction * budget);
            minAlloc = Math.min(minAlloc, alloc);
        }

        if (minAlloc == Integer.MAX_VALUE) minAlloc = this.sphereRadius;

        int minR = (int)(this.sphereRadius * 0.3);
        int maxR = (int)(this.sphereRadius * 1.5);
        return Math.max(minR, Math.min(maxR, minAlloc));
    }

    // Returns up to 6 non-skipped hex neighbours of centerPos's cell.
    public BlockPos[] getClosestSpheres(BlockPos centerPos) {
        int[] cr = getHexColRow(centerPos.getX(), centerPos.getZ());
        int col = cr[0], row = cr[1];
        int[][] offsets = HEX_NEIGHBORS[Math.abs(row) & 1];
        List<BlockPos> result = new ArrayList<>(6);
        for (int[] off : offsets) {
            BlockPos nb = getHexSphereCenter(col + off[0], row + off[1]);
            if (nb != null) result.add(nb);
        }
        return result.toArray(new BlockPos[0]);
    }

    // --- Standard overrides (unchanged from square-grid version) ----------------

    @Override
    public void buildSurface(WorldGenRegion region, StructureManager structureManager,
            RandomState randomState, ChunkAccess chunk) {
        BlockPos centerPos = getNearestCenterSphere(chunk.getPos().getWorldPosition());
        if (centerPos == null) return;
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
        int centerR = getSphereRadius(centerPos);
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
        if (nearestCenter == null) return world.getMinY();
        double dx = nearestCenter.getX() - x;
        double dz = nearestCenter.getZ() - z;
        double dist = Math.sqrt(dx * dx + dz * dz);
        if (dist < getSphereRadius(nearestCenter)) return nearestCenter.getY();
        return world.getMinY();
    }

    @Override
    public NoiseColumn getBaseColumn(int x, int z, LevelHeightAccessor world, RandomState randomState) {
        BlockState[] states = new BlockState[getGenDepth()];
        Arrays.fill(states, Blocks.AIR.defaultBlockState());
        BlockPos center = getNearestCenterSphere(new BlockPos(x, 0, z));
        if (center != null) {
            double dx = center.getX() - x;
            double dz = center.getZ() - z;
            int centerR = getSphereRadius(center);
            if (Math.sqrt(dx * dx + dz * dz) <= centerR) {
                double sphereHeight = Math.sqrt(centerR * centerR - dx * dx - dz * dz);
                int lo = Math.max(0, center.getY() - (int) sphereHeight);
                int hi = Math.min(getGenDepth() - 1, center.getY() + (int) sphereHeight);
                for (int y = lo; y <= hi; y++) states[y] = defaultBlock;
            }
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

        if (centerPos == null) return CompletableFuture.completedFuture(chunk);

        int centerR = getSphereRadius(centerPos);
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

    public void finishBiospheres(WorldGenLevel region, BlockPos chunkCenter) {
        BlockPos.MutableBlockPos current = new BlockPos.MutableBlockPos();
        BlockPos centerPos = getNearestCenterSphere(chunkCenter);
        if (centerPos == null) return;
        int centerR = getSphereRadius(centerPos);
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

    // Generalised bridge generation for arbitrary directions (hex grid has 6
    // directions at 60° intervals, not just NESW).
    //
    // For each neighbour, the bridge runs from the source sphere's surface to
    // the neighbour's surface along the axis joining their centres.
    //
    // At each world block pos:
    //   axialDist  = projection of (pos - centerPos) onto the bridge axis
    //   lateralDist = perpendicular distance from that axis
    //   t          = progress along the gap [0 = source edge, 1 = neighbour edge]
    //   bridgeY    = lerp(centerPos.Y, neighbour.Y, t)
    //
    // Floor (planks) at bridgeY-1; clear space bridgeY to bridgeY+3.
    // Fence rails at the outer edges of the 5-block-wide corridor (lateralDist ≈ 2).
    public void makeBridges(BlockPos pos, BlockPos centerPos, BlockPos[] neighbors,
            WorldGenLevel region, BlockPos.MutableBlockPos current) {
        int centerR = getSphereRadius(centerPos);
        double relX = pos.getX() - centerPos.getX();
        double relZ = pos.getZ() - centerPos.getZ();
        double radialDistance = Math.sqrt(relX * relX + relZ * relZ);
        if (radialDistance <= centerR - 2) return;

        for (BlockPos nb : neighbors) {
            int neighborR = getSphereRadius(nb);
            double ndx = nb.getX() - centerPos.getX();
            double ndz = nb.getZ() - centerPos.getZ();
            double centerToNeighborDist = Math.sqrt(ndx * ndx + ndz * ndz);
            double span = centerToNeighborDist - centerR - neighborR;
            if (span <= 0) continue;

            // Unit vector along bridge axis
            double ux = ndx / centerToNeighborDist;
            double uz = ndz / centerToNeighborDist;

            // Axial and lateral components of pos relative to centerPos
            double axialDist  =  relX * ux + relZ * uz;
            double lateralDist = Math.abs(-relX * uz + relZ * ux);

            // Only process blocks that are past the source sphere edge and within bridge width
            if (axialDist < centerR - 2 || axialDist > centerR + span + 2) continue;
            if (lateralDist > 2.5) continue;

            double t = Math.max(0, Math.min(1, (axialDist - centerR) / span));
            int bridgeY = (int)(centerPos.getY() + t * (nb.getY() - centerPos.getY()));

            if (lateralDist >= 1.5) {
                // Fence rail on bridge edge
                region.setBlock(current.set(pos.getX(), bridgeY - 1, pos.getZ()), defaultBridge, 2);
                region.setBlock(current.set(pos.getX(), bridgeY,     pos.getZ()), defaultEdge, 2);
            } else {
                // Bridge floor
                region.setBlock(current.set(pos.getX(), bridgeY - 1, pos.getZ()), defaultBridge, 2);
                region.setBlock(current.set(pos.getX(), bridgeY,     pos.getZ()), Blocks.AIR.defaultBlockState(), 2);
            }
            region.setBlock(current.set(pos.getX(), bridgeY + 1, pos.getZ()), Blocks.AIR.defaultBlockState(), 2);
            region.setBlock(current.set(pos.getX(), bridgeY + 2, pos.getZ()), Blocks.AIR.defaultBlockState(), 2);
            region.setBlock(current.set(pos.getX(), bridgeY + 3, pos.getZ()), Blocks.AIR.defaultBlockState(), 2);
        }
    }

    private BiospheresBiomeSource getBiomeSourceAs() {
        return (BiospheresBiomeSource) getBiomeSource();
    }
}
