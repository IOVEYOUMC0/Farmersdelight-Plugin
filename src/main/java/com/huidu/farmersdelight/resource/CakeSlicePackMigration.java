package com.huidu.farmersdelight.resource;

import com.huidu.farmersdelight.api.config.ConfigFileUpdater;
import com.huidu.farmersdelight.util.yaml.BukkitYamlValueWriter;
import com.huidu.farmersdelight.util.yaml.YamlFileTransaction;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class CakeSlicePackMigration {
    private static final String RULE = "farmersdelight:cake_slices_from_knife";
    private static final String SOURCE = "vanilla_loots." + RULE;
    private static final List<Map<String, Object>> LEGACY_POOLS = legacyPools();

    private CakeSlicePackMigration() {}

    static int apply(Path file, ConfigurationSection bundled) throws IOException, InvalidConfigurationException {
        if (!Files.isRegularFile(file)) {
            return 0;
        }
        ConfigurationSection rule = ConfigFileUpdater.readYamlFile(file).getConfigurationSection(SOURCE);
        if (rule == null || !"block".equals(rule.getString("type"))
                || !"minecraft:cake".equals(rule.getString("target"))
                || !LEGACY_POOLS.equals(rule.getList("loot.pools"))) {
            return 0;
        }

        List<?> fixed = bundled.getList(SOURCE + ".loot.pools");
        if (fixed == null || fixed.isEmpty()) {
            throw new IOException("Missing bundled loot pools at " + SOURCE);
        }
        var edit = new YamlFileTransaction.SetValue(List.of("vanilla_loots", RULE, "loot", "pools"), fixed);
        var result = YamlFileTransaction.apply(file, List.of(edit), BukkitYamlValueWriter.INSTANCE, null);
        if (!result.written()) {
            throw new IOException(file + ": " + result.reason());
        }
        return 1;
    }

    private static List<Map<String, Object>> legacyPools() {
        // Match the shipped layout so changes to a server's loot pools survive an upgrade.
        var choices = new ArrayList<Map<String, Object>>(7);
        for (int bites = 0; bites <= 6; bites++) {
            choices.add(Map.of(
                    "type", "item",
                    "item", "farmersdelight:cake_slice",
                    "count", 7 - bites,
                    "conditions", List.of(Map.of("type", "match_block_property",
                            "properties", Map.of("bites", Integer.toString(bites))))));
        }
        return List.of(Map.of("rolls", 1, "entries", List.of(Map.of(
                "type", "alternatives", "children", List.copyOf(choices)))));
    }
}
