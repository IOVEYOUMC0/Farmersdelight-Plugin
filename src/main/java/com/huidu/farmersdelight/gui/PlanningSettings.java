package com.huidu.farmersdelight.gui;

import org.bukkit.configuration.ConfigurationSection;

import java.util.Locale;

record PlanningSettings(boolean tracking, boolean planning, Display display, int maxAmount,
                        boolean persist, int debounce, int refresh, int depth, int nodes, int millis) {
    enum Display { GUI_ONLY, CHAT, ACTION_BAR, BOSS_BAR, PLACEHOLDER }

    static final PlanningSettings OFF = new PlanningSettings(false, false, Display.GUI_ONLY,
            64, false, 4, 100, 8, 256, 15);

    static PlanningSettings read(ConfigurationSection root) {
        String tracking = "recipe-tracking.";
        String planner = "recipe-planner.";
        Display display;
        try {
            display = Display.valueOf(root.getString(tracking + "display", "GUI_ONLY").trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            display = Display.GUI_ONLY;
        }
        return new PlanningSettings(root.getBoolean(tracking + "enabled", false),
                root.getBoolean(planner + "enabled", false), display,
                Math.clamp(root.getInt(tracking + "max-amount", 64), 1, 256),
                root.getBoolean(tracking + "persist", false),
                Math.clamp(root.getInt(tracking + "debounce-ticks", 4), 1, 20),
                Math.clamp(root.getInt(tracking + "refresh-ticks", 100), 20, 1200),
                Math.clamp(root.getInt(planner + "max-depth", 8), 1, 12),
                Math.clamp(root.getInt(planner + "max-nodes", 256), 16, 512),
                Math.clamp(root.getInt(planner + "budget-millis", 15), 1, 40));
    }
}
