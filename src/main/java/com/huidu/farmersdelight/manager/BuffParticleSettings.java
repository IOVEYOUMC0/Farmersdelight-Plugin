package com.huidu.farmersdelight.manager;

import com.huidu.farmersdelight.api.buff.CustomBuff;
import com.huidu.farmersdelight.api.config.ConfigSectionReader;
import com.huidu.farmersdelight.api.config.InvalidConfigKeyException;
import org.bukkit.configuration.ConfigurationSection;

import java.util.HashMap;
import java.util.Map;

/** Parsed once per config generation. An absent rule preserves the addon's visibility and color. */
public record BuffParticleSettings(boolean enabled, int interval, boolean hideWhenInvisible, Map<String, Rule> rules) {
    private static final Rule DEFAULT = new Rule(null, -1, null);

    public static BuffParticleSettings read(ConfigurationSection root) {
        ConfigurationSection section = child(root, "particles");
        double interval = ConfigSectionReader.optionalDouble(section, "interval-ticks", 5);
        if (interval < 1 || interval > 1200 || interval != Math.rint(interval)) {
            throw new InvalidConfigKeyException(section, "interval-ticks", interval, "1 to 1200 whole ticks", null);
        }
        Map<String, Rule> rules = new HashMap<>();
        ConfigurationSection buffs = child(section, "buffs");
        if (buffs != null) {
            // Bukkit expands dots in namespaced IDs into intermediate sections.
            for (String path : buffs.getKeys(true)) {
                if (buffs.isConfigurationSection(path)) continue;
                int dot = path.lastIndexOf('.');
                if (dot < 1) throw new InvalidConfigKeyException(buffs, path, buffs.get(path), "a section", null);
                String id = path.substring(0, dot);
                String key = path.substring(dot + 1);
                ConfigurationSection entry = child(buffs, id);
                if (!key.equals("color") && !key.equals("enabled") && !key.equals("chance")) {
                    throw new InvalidConfigKeyException(entry, key, entry.get(key), "enabled, color or chance", null);
                }
                rules.computeIfAbsent(id, ignored -> rule(entry));
            }
        }
        return new BuffParticleSettings(ConfigSectionReader.optionalBoolean(section, "enabled", true), (int) interval,
                ConfigSectionReader.optionalBoolean(section, "hide-when-invisible", true), Map.copyOf(rules));
    }

    private static Rule rule(ConfigurationSection entry) {
        Boolean enabled = entry.contains("enabled")
                ? ConfigSectionReader.optionalBoolean(entry, "enabled", true) : null;
        String color = ConfigSectionReader.optionalString(entry, "color");
        if (color != null && !color.matches("#[a-fA-F0-9]{6}")) {
            throw new InvalidConfigKeyException(entry, "color", color, "a quoted #RRGGBB value", null);
        }
        Double chance = entry.contains("chance")
                ? ConfigSectionReader.optionalDouble(entry, "chance", 1.0) : null;
        if (chance != null && !(chance >= 0 && chance <= 1)) {
            throw new InvalidConfigKeyException(entry, "chance", chance, "a probability from 0 to 1", null);
        }
        return new Rule(enabled, color == null ? -1 : Integer.parseInt(color.substring(1), 16), chance);
    }

    private static ConfigurationSection child(ConfigurationSection parent, String key) {
        if (parent == null || !parent.contains(key)) return null;
        if (parent.get(key) instanceof ConfigurationSection child) return child;
        throw new InvalidConfigKeyException(parent, key, parent.get(key), "a section", null);
    }

    int color(CustomBuff buff, int level) {
        Rule rule = rules.getOrDefault(buff.id(), DEFAULT);
        if (!enabled || Boolean.FALSE.equals(rule.enabled)) return -1;
        int rgb = rule.rgb >= 0 ? rule.rgb : buff.particleColor(level);
        if (rgb == -1 && Boolean.TRUE.equals(rule.enabled)) rgb = buff.effectColor();
        return rgb >= 0 && rgb <= 0xffffff ? rgb : -1;
    }

    double chance(CustomBuff buff, int level) {
        Rule rule = rules.getOrDefault(buff.id(), DEFAULT);
        double chance = rule.chance == null ? buff.particleChance(level) : rule.chance;
        return chance > 0 && chance <= 1 ? chance : 0;
    }

    record Rule(Boolean enabled, int rgb, Double chance) {}
}
