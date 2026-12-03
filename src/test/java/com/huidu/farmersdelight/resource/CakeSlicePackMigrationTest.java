package com.huidu.farmersdelight.resource;

import com.huidu.farmersdelight.api.config.ConfigFileUpdater;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CakeSlicePackMigrationTest {
    private static final Path BUNDLED = Path.of(
            "src/main/resources/craftengine/farmersdelight/configuration/vanilla_loots.yml");
    private static final String RULE = "  farmersdelight:cake_slices_from_knife:\n";
    private static final String POOLS = "vanilla_loots.farmersdelight:cake_slices_from_knife.loot.pools";
    private static final String NEIGHBOR = """
              "example:custom_loot":
                type: block
                target: minecraft:carved_pumpkin
            """;

    @TempDir Path dir;

    @Test
    void upgradesAllSevenCountsOnceAndKeepsNeighboringRules() throws Exception {
        YamlConfiguration bundled = ConfigFileUpdater.readYamlFile(BUNDLED);
        Path installed = dir.resolve("vanilla_loots.yml");
        Files.writeString(installed, legacyConfig() + NEIGHBOR);

        assertEquals(1, CakeSlicePackMigration.apply(installed, bundled));
        assertEquals(bundled.getList(POOLS), ConfigFileUpdater.readYamlFile(installed).getList(POOLS));
        String upgraded = Files.readString(installed);
        assertTrue(upgraded.endsWith(NEIGHBOR));
        assertEquals(0, CakeSlicePackMigration.apply(installed, bundled));
        assertEquals(upgraded, Files.readString(installed));
    }

    @Test
    void leavesCustomizedAndRemovedLootRulesAsTheyAre() throws Exception {
        YamlConfiguration bundled = ConfigFileUpdater.readYamlFile(BUNDLED);
        Path installed = dir.resolve("vanilla_loots.yml");
        String customized = legacyConfig().replace("                  count: 7\n", "                  count: 3\n");
        Files.writeString(installed, customized);

        assertEquals(0, CakeSlicePackMigration.apply(installed, bundled));
        assertEquals(customized, Files.readString(installed));

        String withoutCake = "vanilla_loots:\n" + NEIGHBOR;
        Files.writeString(installed, withoutCake);
        assertEquals(0, CakeSlicePackMigration.apply(installed, bundled));
        assertEquals(withoutCake, Files.readString(installed));
    }

    @Test
    void refusesToRewriteAnUnsupportedYamlShape() throws Exception {
        YamlConfiguration bundled = ConfigFileUpdater.readYamlFile(BUNDLED);
        Path installed = dir.resolve("vanilla_loots.yml");
        String old = legacyConfig() + NEIGHBOR + """
                note: |
                  Server notes
                """;
        Files.writeString(installed, old);

        assertThrows(IOException.class, () -> CakeSlicePackMigration.apply(installed, bundled));
        assertEquals(old, Files.readString(installed));
    }

    private static String legacyConfig() throws IOException {
        String text = Files.readString(BUNDLED);
        String cake = text.substring(text.indexOf(RULE));
        String old = cake.replaceAll("(?m)^                  functions:\n"
                + "                    - type: set_count\n                      count: ([1-7])$", "                  count: $1");
        return "vanilla_loots:\n" + old;
    }
}
