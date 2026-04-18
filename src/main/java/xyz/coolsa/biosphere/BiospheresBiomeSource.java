package xyz.coolsa.biosphere;

import com.google.common.collect.ImmutableList;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.RegistryCodecs;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.WorldgenRandom;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

public class BiospheresBiomeSource extends BiomeSource {

    public static final MapCodec<BiospheresBiomeSource> CODEC = RecordCodecBuilder.mapCodec(instance ->
        instance.group(
            RegistryCodecs.homogeneousList(Registries.BIOME).fieldOf("biomes").forGetter(src -> src.biomes),
            Codec.LONG.fieldOf("seed").forGetter(src -> src.seed),
            Codec.INT.listOf().optionalFieldOf("weights", List.of()).forGetter(src -> src.biomeWeights)
        ).apply(instance, BiospheresBiomeSource::new)
    );

    public static final List<ResourceKey<Biome>> SPHERE_BIOME_KEYS = ImmutableList.of(
        Biomes.PLAINS, Biomes.FOREST, Biomes.BADLANDS, Biomes.BEACH, Biomes.JUNGLE,
        Biomes.CRIMSON_FOREST, Biomes.WARPED_FOREST, Biomes.MUSHROOM_FIELDS, Biomes.DESERT,
        Biomes.DARK_FOREST, Biomes.SNOWY_PLAINS, Biomes.BAMBOO_JUNGLE, Biomes.BASALT_DELTAS,
        Biomes.FLOWER_FOREST, Biomes.SNOWY_TAIGA, Biomes.TAIGA, Biomes.LUSH_CAVES,
        Biomes.SWAMP, Biomes.NETHER_WASTES, Biomes.ICE_SPIKES
    );

    protected final long seed;
    protected final int sphereDistance;
    protected final int sphereRadius;
    protected final HolderSet<Biome> biomes;
    private final List<Holder<Biome>> sphereBiomeList;
    // Parallel to sphereBiomeList. Missing entries default to 1.
    final List<Integer> biomeWeights;
    private final int totalWeight;

    public BiospheresBiomeSource(HolderSet<Biome> biomes, long seed, List<Integer> rawWeights) {
        this.seed = seed;
        this.sphereDistance = Biospheres.bsconfig.sphereRadius * 4;
        this.sphereRadius = Biospheres.bsconfig.sphereRadius;
        this.biomes = biomes;
        List<Holder<Biome>> all = biomes.stream().toList();
        // last entry is THE_VOID (used outside spheres)
        this.sphereBiomeList = all.size() > 1 ? all.subList(0, all.size() - 1) : all;

        List<Integer> weights = new ArrayList<>(this.sphereBiomeList.size());
        int total = 0;
        for (int i = 0; i < this.sphereBiomeList.size(); i++) {
            int w = (i < rawWeights.size()) ? Math.max(1, rawWeights.get(i)) : 1;
            weights.add(w);
            total += w;
        }
        this.biomeWeights = Collections.unmodifiableList(weights);
        this.totalWeight = total;
    }

    @Override
    protected MapCodec<? extends BiomeSource> codec() {
        return CODEC;
    }

    @Override
    protected Stream<Holder<Biome>> collectPossibleBiomes() {
        return biomes.stream();
    }

    @Override
    public Holder<Biome> getNoiseBiome(int biomeX, int biomeY, int biomeZ, Climate.Sampler sampler) {
        if (getDistanceFromSphere(biomeX + 1, biomeZ + 1) < this.sphereRadius + 6) {
            return getBiomeHolderForSphere(biomeX, biomeZ);
        }
        List<Holder<Biome>> all = biomes.stream().toList();
        return all.get(all.size() - 1);
    }

    public double getDistanceFromSphere(int biomeX, int biomeZ) {
        int centerX = (int) Math.round(biomeX * 4 / (double) this.sphereDistance) * this.sphereDistance;
        int centerZ = (int) Math.round(biomeZ * 4 / (double) this.sphereDistance) * this.sphereDistance;
        double dx = centerX - biomeX * 4;
        double dz = centerZ - biomeZ * 4;
        return Math.sqrt(dx * dx + dz * dz);
    }

    public Holder<Biome> getBiomeHolderForSphere(int biomeX, int biomeZ) {
        int centerX = (int) Math.round(biomeX * 4 / (double) this.sphereDistance) * this.sphereDistance;
        int centerZ = (int) Math.round(biomeZ * 4 / (double) this.sphereDistance) * this.sphereDistance;
        long sphereSeed = (long) centerX * 341873128712L ^ (long) centerZ * 132897987541L ^ this.seed;
        WorldgenRandom random = new WorldgenRandom(new LegacyRandomSource(sphereSeed));
        int roll = random.nextInt(totalWeight);
        for (int i = 0; i < sphereBiomeList.size(); i++) {
            roll -= biomeWeights.get(i);
            if (roll < 0) return sphereBiomeList.get(i);
        }
        return sphereBiomeList.get(sphereBiomeList.size() - 1);
    }

    public ResourceKey<Biome> getBiomeKeyForSphere(int biomeX, int biomeZ) {
        return getBiomeHolderForSphere(biomeX, biomeZ).unwrapKey().orElse(Biomes.PLAINS);
    }
}
