package xyz.coolsa.biosphere;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.api.ModInitializer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.Registry;
import net.minecraft.resources.Identifier;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;

public class Biospheres implements ModInitializer {
    public static BiosphereConfig bsconfig = new BiosphereConfig(48, 5, 12);
    public Gson daData = new GsonBuilder()
        .setPrettyPrinting()
        .setFieldNamingPolicy(FieldNamingPolicy.UPPER_CAMEL_CASE)
        .create();
    Path configPath = Paths.get("config/biospheres.json");

    public void saveDaData() {
        try {
            if (configPath.toFile().exists()) {
                bsconfig = daData.fromJson(new String(Files.readAllBytes(configPath)), BiosphereConfig.class);
            } else {
                Files.createDirectories(configPath.getParent());
                Files.write(configPath, Collections.singleton(daData.toJson(bsconfig)));
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    @Override
    public void onInitialize() {
        saveDaData();
        Registry.register(BuiltInRegistries.CHUNK_GENERATOR,
            Identifier.fromNamespaceAndPath("coolsa", "biosphere"),
            BiospheresChunkGenerator.CODEC);
        Registry.register(BuiltInRegistries.CHUNK_GENERATOR,
            Identifier.fromNamespaceAndPath("coolsa", "naturalbiosphere"),
            OverworldBiosphereGen.CODEC);
        Registry.register(BuiltInRegistries.BIOME_SOURCE,
            Identifier.fromNamespaceAndPath("coolsa", "biosphere_biomes"),
            BiospheresBiomeSource.CODEC);
        System.out.println("Loaded Biospheres Mod!");
    }
}
