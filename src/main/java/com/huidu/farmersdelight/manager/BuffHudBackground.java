package com.huidu.farmersdelight.manager;

import com.huidu.farmersdelight.api.config.ConfigSectionReader;
import com.huidu.farmersdelight.api.config.InvalidConfigKeyException;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.configuration.ConfigurationSection;

import java.util.Locale;

/** All layers are scoped to the title. The selected vanilla bar color belongs to the server's pack. */
record BuffHudBackground(boolean rail, BossBar.Color barColor, Component fill,
                         Component beneficialBorder, Component harmfulBorder, Component neutralBorder) {
    static final Key FONT = Key.key("farmersdelight:buff_background");

    static BuffHudBackground read(ConfigurationSection display) {
        if (display != null && display.isSet("background") && !display.isConfigurationSection("background")) {
            throw new InvalidConfigKeyException(display, "background", display.get("background"), "a section", null);
        }
        ConfigurationSection section = display == null ? null : display.getConfigurationSection("background");
        String color = ConfigSectionReader.optionalString(section, "bossbar-color", "WHITE");
        BossBar.Color bar;
        try {
            bar = BossBar.Color.valueOf(color.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            throw new InvalidConfigKeyException(section, "bossbar-color", color, "a vanilla BossBar color", invalid);
        }
        double opacity = ConfigSectionReader.optionalDouble(section, "icon-opacity", 100);
        if (!(opacity >= 0 && opacity <= 100 && opacity % 25 == 0)) {
            throw new InvalidConfigKeyException(section, "icon-opacity", opacity, "0, 25, 50, 75 or 100", null);
        }
        // Alpha is part of the bitmap. Text color multiplies the grayscale layer without tinting the icon.
        int index = (int) opacity / 25;
        TextColor border = rgb(section, "border-color", TextColor.color(0x29292c));
        return new BuffHudBackground(ConfigSectionReader.optionalBoolean(section, "rail", true), bar,
                layer(0xe050, index, rgb(section, "color", TextColor.color(0x414144))),
                layer(0xe060, index, rgb(section, "beneficial-border-color", border)),
                layer(0xe060, index, rgb(section, "harmful-border-color", border)),
                layer(0xe060, index, rgb(section, "neutral-border-color", border)));
    }

    private static TextColor rgb(ConfigurationSection section, String key, TextColor fallback) {
        String value = ConfigSectionReader.optionalString(section, key);
        if (value == null) return fallback;
        if (!value.matches("#[0-9a-fA-F]{6}")) {
            throw new InvalidConfigKeyException(section, key, value, "a quoted #RRGGBB value", null);
        }
        return TextColor.color(Integer.parseInt(value.substring(1), 16));
    }

    private static Component layer(int base, int index, TextColor color) {
        return index == 0 ? Component.empty() : Component.text((char) (base + index), color).font(FONT);
    }

    Component border(String category) {
        if ("harmful".equals(category)) return harmfulBorder;
        if ("neutral".equals(category)) return neutralBorder;
        return beneficialBorder;
    }
}
