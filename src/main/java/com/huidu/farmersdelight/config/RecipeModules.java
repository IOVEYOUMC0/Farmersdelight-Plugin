package com.huidu.farmersdelight.config;

import org.bukkit.configuration.ConfigurationSection;

/** Each successful configuration load publishes both switches as one immutable snapshot. */
public record RecipeModules(boolean search, boolean favorites) {
    private static volatile RecipeModules current = new RecipeModules(false, false);

    public static RecipeModules current() {
        return current;
    }

    public static void reload(ConfigurationSection config) {
        current = new RecipeModules(config.getBoolean("recipe-search.enabled", false),
                config.getBoolean("recipe-favorites.enabled", false));
    }

    public static void reset() {
        current = new RecipeModules(false, false);
    }
}
