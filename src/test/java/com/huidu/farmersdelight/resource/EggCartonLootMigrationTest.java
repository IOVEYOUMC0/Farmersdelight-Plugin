package com.huidu.farmersdelight.resource;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class EggCartonLootMigrationTest {

    @TempDir
    Path temp;

    @Test
    void removesOnlyTheKnownDuplicateTemplateAndIsIdempotent() throws Exception {
        Path file = temp.resolve("blocks.yml");
        Files.writeString(file, """
                block:
                  farmersdelight:egg_carton:
                    template:
                    - farmersdelight:block_item_template
                    - farmersdelight:block_loot_template
                    settings:
                      tags:
                      - custom:builder_choice
                  farmersdelight:other:
                    template: farmersdelight:block_loot_template
                """);

        assertEquals(1, EggCartonLootMigration.apply(file));
        YamlConfiguration config = new YamlConfiguration();
        config.load(file.toFile());
        assertEquals(java.util.List.of("farmersdelight:block_item_template"),
                config.getStringList("block.farmersdelight:egg_carton.template"));
        assertEquals(java.util.List.of("custom:builder_choice"), config.getStringList(
                "block.farmersdelight:egg_carton.settings.tags"));
        assertEquals("farmersdelight:block_loot_template", config.getString("block.farmersdelight:other.template"));
        assertEquals(0, EggCartonLootMigration.apply(file));
    }

    @Test
    void anOperatorCustomizedTemplateListIsPreservedApartFromTheDuplicateEntry() throws Exception {
        Path file = temp.resolve("custom.yml");
        Files.writeString(file, """
                block:
                  farmersdelight:egg_carton:
                    template:
                    - custom:operator_template
                    - farmersdelight:block_loot_template
                """);

        assertEquals(1, EggCartonLootMigration.apply(file));
        YamlConfiguration config = new YamlConfiguration();
        config.load(file.toFile());
        assertEquals(java.util.List.of("custom:operator_template"),
                config.getStringList("block.farmersdelight:egg_carton.template"));
        assertFalse(config.getStringList("block.farmersdelight:egg_carton.template")
                .contains("farmersdelight:block_loot_template"));
    }

    @Test
    void removesTheDuplicateWhenAnOlderPackUsesAScalarTemplate() throws Exception {
        Path file = temp.resolve("scalar.yml");
        Files.writeString(file, """
                block:
                  farmersdelight:egg_carton:
                    template: farmersdelight:block_loot_template
                """);

        assertEquals(1, EggCartonLootMigration.apply(file));
        YamlConfiguration config = new YamlConfiguration();
        config.load(file.toFile());
        assertFalse(config.isSet("block.farmersdelight:egg_carton.template"));
    }
}
