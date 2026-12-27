package com.huidu.farmersdelight.api.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigFileUpdaterTest {

    @Test
    void downgradeLeavesConfigurationAndCommentsUnchanged() {
        YamlConfiguration bundled = new YamlConfiguration();
        bundled.set("config-version", 2);
        bundled.set("new-setting", "default");
        bundled.setComments("new-setting", List.of("Bundled comment"));
        YamlConfiguration existing = new YamlConfiguration();
        existing.set("config-version", 3);
        existing.set("legacy-setting", "custom");
        existing.set("retired-setting", "keep");
        existing.setComments("legacy-setting", List.of("Operator comment"));
        String before = existing.saveToString();
        ConfigUpdatePolicy policy = ConfigUpdatePolicy.builder()
                .migrate("legacy-setting", "renamed-setting")
                .retire("retired-setting")
                .build();

        ConfigUpdateReport report = ConfigFileUpdater.applyTo(bundled, existing, policy);

        assertTrue(report.downgraded());
        assertEquals(3, report.fromVersion());
        assertEquals(2, report.toVersion());
        assertTrue(report.migratedKeys().isEmpty());
        assertTrue(report.retiredKeys().isEmpty());
        assertEquals(0, report.addedKeys());
        assertEquals(before, existing.saveToString());
    }

    @Test
    void upgradeStillMigratesRetiresAndAddsKeysBeforeStampingVersion() {
        YamlConfiguration bundled = new YamlConfiguration();
        bundled.set("config-version", 3);
        bundled.set("new-setting", "default");
        YamlConfiguration existing = new YamlConfiguration();
        existing.set("config-version", 2);
        existing.set("legacy-setting", "custom");
        existing.set("retired-setting", "remove");
        ConfigUpdatePolicy policy = ConfigUpdatePolicy.builder()
                .migrate("legacy-setting", "renamed-setting")
                .retire("retired-setting")
                .build();

        ConfigUpdateReport report = ConfigFileUpdater.applyTo(bundled, existing, policy);

        assertFalse(report.downgraded());
        assertEquals(List.of(new ConfigKeyRename("legacy-setting", "renamed-setting")), report.migratedKeys());
        assertEquals(List.of("retired-setting"), report.retiredKeys());
        assertEquals("custom", existing.getString("renamed-setting"));
        assertFalse(existing.isSet("legacy-setting"));
        assertFalse(existing.isSet("retired-setting"));
        assertEquals("default", existing.getString("new-setting"));
        assertEquals(3, existing.getInt("config-version"));
    }

    @Test
    void copiesOneLegacySectionToMultipleMissingTargetsWithoutRemovingTheSource() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("enchantments.table.enabled", false);
        config.set("enchantments.table.enchantments", List.of("minecraft:fortune"));

        assertTrue(ConfigFileUpdater.copyPathIfMissing(
                config,
                "enchantments.table",
                "enchantments.groups.knives.table"
        ));
        assertTrue(ConfigFileUpdater.copyPathIfMissing(
                config,
                "enchantments.table",
                "enchantments.groups.skillet.table"
        ));
        assertFalse(ConfigFileUpdater.copyPathIfMissing(
                config,
                "enchantments.table",
                "enchantments.groups.knives.table"
        ));

        assertFalse(config.getBoolean("enchantments.groups.knives.table.enabled"));
        assertFalse(config.getBoolean("enchantments.groups.skillet.table.enabled"));
        assertEquals(
                List.of("minecraft:fortune"),
                config.getStringList("enchantments.groups.skillet.table.enchantments")
        );
        assertTrue(config.isSet("enchantments.table"));
    }
}
