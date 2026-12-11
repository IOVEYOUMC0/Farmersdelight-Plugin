package com.huidu.farmersdelight.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigBootstrapBuffMigrationTest {

    @Test
    void legacyBuffValuesReplaceBundledDefaultsAndPreserveNewDefaults() throws Exception {
        YamlConfiguration legacy = new YamlConfiguration();
        legacy.loadFromString("""
                enabled: false
                persistence:
                  restore-retry-delay-ticks: 12
                display:
                  backend: icon_hud
                  layout-mode: combined
                  buffs:
                    brew_in_test:buff:
                      icon: test:legacy_icon
                comfort:
                  heal-amount: 2.5
                nourishment-always-eat: false
                custom-setting: retained
                """);

        YamlConfiguration bundled = new YamlConfiguration();
        bundled.loadFromString("""
                enabled: true
                persistence:
                  restore-retry-delay-ticks: 40
                display:
                  backend: bossbar
                  layout-mode: stacked
                comfort:
                  heal-amount: 1.0
                  heal-interval-ticks: 80
                nourishment-always-eat: true
                """);

        ConfigBootstrap.mergeLegacyBuffConfig(legacy, bundled);

        assertEquals(false, bundled.getBoolean("enabled"));
        assertEquals(12, bundled.getInt("persistence.restore-retry-delay-ticks"));
        assertEquals("icon_hud", bundled.getString("display.backend"));
        assertEquals("combined", bundled.getString("display.layout-mode"));
        assertEquals("test:legacy_icon", bundled.getString("display.buffs.brew_in_test:buff.icon"));
        assertEquals(2.5, bundled.getDouble("comfort.heal-amount"), 0.0001);
        assertEquals(80, bundled.getInt("comfort.heal-interval-ticks"));
        assertEquals(false, bundled.getBoolean("nourishment-always-eat"));
        assertEquals("retained", bundled.getString("custom-setting"));
    }

    @Test
    void emptyLegacySectionsDoNotEraseNewFileEntries() throws Exception {
        YamlConfiguration legacy = new YamlConfiguration();
        legacy.loadFromString("display: {}\n");

        YamlConfiguration target = new YamlConfiguration();
        target.loadFromString("""
                display:
                  backend: betterhud
                  buffs:
                    example:buff:
                      visible: true
                """);

        ConfigBootstrap.mergeLegacyBuffConfig(legacy, target);

        assertEquals("betterhud", target.getString("display.backend"));
        assertTrue(target.getBoolean("display.buffs.example:buff.visible"));
    }

    @Test
    void modernBuffPathsWinConflictsWhileLegacyAliasesFillMissingSettings() throws Exception {
        YamlConfiguration mainConfig = new YamlConfiguration();
        mainConfig.loadFromString("""
                buff:
                  enabled: false
                  display:
                    backend: icon_hud
                bossbar:
                  backend: betterhud
                  layout-mode: combined
                buff-persistence:
                  restore-retry-delay-ticks: 15
                comfort-foods:
                  heal-amount: 2.0
                nourishment-foods-enabled: false
                """);

        var migrated = ConfigBootstrap.collectLegacyBuffConfig(mainConfig);

        assertEquals(false, migrated.getBoolean("enabled"));
        assertEquals("icon_hud", migrated.getString("display.backend"));
        assertEquals("combined", migrated.getString("display.layout-mode"));
        assertEquals(15, migrated.getInt("persistence.restore-retry-delay-ticks"));
        assertEquals(2.0, migrated.getDouble("comfort.heal-amount"), 0.0001);
        assertEquals(false, migrated.getBoolean("nourishment.enabled"));
        assertTrue(mainConfig.isConfigurationSection("buff"),
                "collecting values must not remove the original config before the file write succeeds");
    }
}
