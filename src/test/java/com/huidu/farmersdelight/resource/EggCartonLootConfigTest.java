package com.huidu.farmersdelight.resource;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class EggCartonLootConfigTest {

    private static final Path BLOCKS = Path.of(
            "src", "main", "resources", "craftengine", "farmersdelight", "configuration", "blocks.yml");

    @Test
    void eggCartonUsesOnlyTheSlabLootTable() throws Exception {
        YamlConfiguration config = new YamlConfiguration();
        config.load(BLOCKS.toFile());

        String path = "block.farmersdelight:egg_carton";
        assertFalse(config.getStringList(path + ".template")
                        .contains("farmersdelight:block_loot_template"),
                "the generic self-loot template would add a second carton drop");
        assertEquals("default:loot_table/slab", config.getString(path + ".loot.template"));
    }
}
