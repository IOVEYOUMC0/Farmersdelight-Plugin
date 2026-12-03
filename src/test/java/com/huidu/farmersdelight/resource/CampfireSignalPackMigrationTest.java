package com.huidu.farmersdelight.resource;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CampfireSignalPackMigrationTest {
    @TempDir Path dir;

    @Test
    void upgradesBothTaggedBalesOnceAndPreservesTheServerOwnersConfig() throws IOException {
        Path file = dir.resolve("blocks.yml");
        String neighboringBlock = """
                  "farmersdelight:next_block":
                    behavior:
                    - type: bouncing_block
                      fall_damage_multiplier: 0.6
                """;
        Files.writeString(file, """
                block:
                  farmersdelight:rice_bale:
                    behavior:
                    - type: bouncing_block
                      fall_damage_multiplier: 0.25
                    settings:
                      tags:
                      - farmersdelight:campfire_signal_smoke
                  'farmersdelight:straw_bale':
                    settings:
                      tags: [farmersdelight:campfire_signal_smoke]
                    behavior:
                      type: bouncing_block
                      fall_damage_multiplier: 0.3
                """ + neighboringBlock);

        assertEquals(1, CampfireSignalPackMigration.apply(file));
        String upgraded = Files.readString(file);
        assertTrue(upgraded.endsWith(neighboringBlock));
        YamlConfiguration config = YamlConfiguration.loadConfiguration(file.toFile());
        Map<String, String> signal = Map.of("type", "farmersdelight:campfire_signal_smoke");
        assertEquals(List.of(Map.of("type", "bouncing_block", "fall_damage_multiplier", 0.25), signal),
                config.getMapList("block.farmersdelight:rice_bale.behavior"));
        assertEquals(List.of(Map.of("type", "bouncing_block", "fall_damage_multiplier", 0.3), signal),
                config.getMapList("block.farmersdelight:straw_bale.behavior"));
        assertEquals(0, CampfireSignalPackMigration.apply(file));
        assertEquals(upgraded, Files.readString(file));
    }

    @Test
    void leavesAnUntaggedBaleUntouched() throws IOException {
        Path file = dir.resolve("blocks.yml");
        String old = """
                block:
                  farmersdelight:rice_bale:
                    behavior:
                    - type: bouncing_block
                    settings:
                      tags: [example:decoration]
                """;
        Files.writeString(file, old);
        assertEquals(0, CampfireSignalPackMigration.apply(file));
        assertEquals(old, Files.readString(file));
    }

    @Test
    void preservesTheWholeFileWhenItsStructureCannotBeEditedSafely() throws IOException {
        Path file = dir.resolve("blocks.yml");
        String old = """
                block:
                  farmersdelight:straw_bale:
                    settings:
                      tags: [farmersdelight:campfire_signal_smoke]
                  example:another_block:
                    name: |
                      multiline string
                """;
        Files.writeString(file, old);
        assertThrows(IOException.class, () -> CampfireSignalPackMigration.apply(file));
        assertEquals(old, Files.readString(file));
    }
}
