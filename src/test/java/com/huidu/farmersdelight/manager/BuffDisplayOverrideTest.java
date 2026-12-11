package com.huidu.farmersdelight.manager;

import com.huidu.farmersdelight.api.buff.BuffDisplaySettings;
import com.huidu.farmersdelight.api.buff.CustomBuff;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BuffDisplayOverrideTest {

    @Test
    void resolvedDisplayMetadataIncludesPluginConfigOverrides() {
        BuffBossbarManager manager = new BuffBossbarManager(null);
        YamlConfiguration config = new YamlConfiguration();
        config.set("backend", "betterhud");
        ConfigurationSection overrides = config.createSection("buffs");
        ConfigurationSection buffOverride = overrides.createSection("example:buff");
        buffOverride.set("icon", "example:buff_icon");
        buffOverride.set("priority", 42);
        buffOverride.set("show-duration", false);
        buffOverride.set("show-amplifier", true);
        buffOverride.set("category", "harmful");
        buffOverride.set("visible", false);
        manager.applyConfig(config, true);

        CustomBuff buff = new CustomBuff() {
            @Override
            public String id() {
                return "example:buff";
            }

            @Override
            public boolean isActive(org.bukkit.entity.Player player) {
                return false;
            }

            @Override
            public void remove(org.bukkit.entity.Player player) {
            }

            @Override
            public BuffDisplaySettings display() {
                return new BuffDisplaySettings("", 0, true, false, "beneficial", true);
            }
        };

        assertEquals(new BuffDisplaySettings("example:buff_icon", 42, false, true, "harmful", false),
                manager.displaySettings(buff));
    }
}
