package com.huidu.farmersdelight.resource;

import com.huidu.farmersdelight.api.config.ConfigFileUpdater;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PumpkinSlicePackMigrationTest {
    @TempDir Path folder;

    @Test
    void eggTagsOnlyChangeInUnmodifiedLegacyRecipes() throws Exception {
        Path file = folder.resolve("items.yml");
        String custom = """
                items:
                  custom:local_item:
                    settings:
                      tags:
                        - "#c:eggs"
                # "#minecraft:eggs"
                recipes:
                """;
        String fried = """
                  farmersdelight:fried_egg:
                    type: smelting
                    experience: 0.35
                    category: food
                    time: 200
                    ingredient: '#minecraft:eggs'
                    result:
                      id: farmersdelight:fried_egg
                      count: 1
                """;
        String changed = fried.replace("time: 200", "time: 210").replace("'", "\"");
        Files.writeString(file, custom + changed);
        assertEquals(0, ResourceInstaller.migrateItemsEggTag(file));
        assertEquals(custom + changed, Files.readString(file));
        Files.writeString(file, custom + fried);
        assertEquals(1, ResourceInstaller.migrateItemsEggTag(file));
        assertEquals(custom + fried.replace("#minecraft:eggs", "#eggs"), Files.readString(file));
        assertEquals(0, ResourceInstaller.migrateItemsEggTag(file));
        try (var files = Files.list(folder)) {
            assertEquals(custom + fried, Files.readString(files.filter(p -> p.toString().endsWith(".bak"))
                    .findFirst().orElseThrow()));
        }
    }

    @Test
    void migratesAllSevenCompleteRecipesWithoutChangingNeighboursOrLineEndings() throws Exception {
        Path file = folder.resolve("items.yml");
        String source = Files.readString(Path.of("src/main/resources/craftengine/farmersdelight/configuration/recipes.yml"))
                .replace("\r\n", "\n");
        StringBuilder recipes = new StringBuilder("recipes:\n");
        for (String entry : source.split("(?m)(?=^  farmersdelight:)")) {
            if (entry.contains("#minecraft:eggs")) recipes.append(entry.stripTrailing()).append("\n\n  # next\n");
        }
        String other = "  local:other:\n    ingredient: \"#c:eggs\"\n";
        String text = recipes.toString().replace("#minecraft:eggs", "#c:eggs").replace("\n", "\r\n");
        assertEquals(7, text.lines().filter(line -> line.contains("#c:eggs")).count());
        Files.writeString(file, text + other);
        assertEquals(1, ResourceInstaller.migrateItemsEggTag(file));
        assertEquals(text.replace("#c:eggs", "#eggs") + other, Files.readString(file));
        assertEquals(0, ResourceInstaller.migrateItemsEggTag(file));
    }

    @Test
    void restoresVanillaPieCompostOnlyForTheOldPlacementDefinition() throws Exception {
        Path source = Path.of("src/main/resources/craftengine/farmersdelight/configuration/items.yml");
        var bundled = ConfigFileUpdater.readYamlFile(source);
        assertEquals(1.0, bundled.getDouble("items.minecraft:pumpkin_pie.settings.compost_probability"));
        Path installed = folder.resolve("items.yml");
        String updated = Files.readString(source).replace("\r\n", "\n");
        String end = "      block: farmersdelight:pumpkin_pie\n";
        String old = updated.replace(end + "    settings:\n      compost_probability: 1.0\n", end);
        Files.writeString(installed, old);
        assertEquals(1, ResourceInstaller.migratePumpkinItems(installed, bundled));
        assertEquals(updated, Files.readString(installed));
        assertEquals(0, ResourceInstaller.migratePumpkinItems(installed, bundled));
        for (String custom : new String[]{
                old.replace(end, "      block: local:my_pie\n"),
                old.replace(end, end + "    settings:\n      compost_probability: 0.0\n"),
                old.replace(end, end + "    settings: {}\n")}) {
            Files.writeString(installed, custom);
            assertEquals(0, ResourceInstaller.migratePumpkinItems(installed, bundled));
            assertEquals(custom, Files.readString(installed));
        }
    }

    @Test
    void removesOnlyTheOldDefaultDuplicateFromInstalledPacks() throws Exception {
        Path source = Path.of("src/main/resources/craftengine/farmersdelight/configuration/items.yml");
        var bundled = ConfigFileUpdater.readYamlFile(source);
        Path installed = folder.resolve("items.yml");
        String updated = Files.readString(source).replace("\r\n", "\n");
        String slice = "  farmersdelight:pumpkin_pie_slice:\n";
        String template = "    template: farmersdelight:pie_slice_template\n";
        String duplicate = """
                    events:
                      - on: consume
                        functions:
                          - type: potion_effect
                            potion-effect: minecraft:speed
                            duration: 600
                            amplifier: 0
                            particles: false
                """;
        String oldPack = updated.replace(slice + template, slice + template + duplicate);
        Files.writeString(installed, oldPack);
        assertEquals(1, ResourceInstaller.migratePumpkinItems(installed, bundled));
        assertFalse(ConfigFileUpdater.readYamlFile(installed).isSet("items.farmersdelight:pumpkin_pie_slice.events"));
        assertEquals(updated, Files.readString(installed));
        assertEquals(0, ResourceInstaller.migratePumpkinItems(installed, bundled));

        String customized = oldPack.replace(slice + template + duplicate,
                slice + template + duplicate.replace("duration: 600", "duration: 900"));
        assertTrue(customized.contains("duration: 900"));
        Files.writeString(installed, customized);
        assertEquals(0, ResourceInstaller.migratePumpkinItems(installed, bundled));
        assertEquals(customized, Files.readString(installed));
    }
}
