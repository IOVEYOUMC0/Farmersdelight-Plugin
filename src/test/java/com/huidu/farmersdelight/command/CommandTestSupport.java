package com.huidu.farmersdelight.command;

import com.huidu.farmersdelight.config.RecipeModules;
import com.huidu.farmersdelight.i18n.I18n;
import org.bukkit.configuration.file.YamlConfiguration;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

final class CommandTestSupport {
    private CommandTestSupport() {}

    static AutoCloseable recipeModules(boolean search, boolean favorites) {
        var old = RecipeModules.current();
        loadModules(search, favorites);
        return () -> loadModules(old.search(), old.favorites());
    }

    private static void loadModules(boolean search, boolean favorites) {
        var config = new YamlConfiguration();
        config.set("recipe-search.enabled", search);
        config.set("recipe-favorites.enabled", favorites);
        RecipeModules.reload(config);
    }

    static AutoCloseable locale(String lang) throws Exception {
        return locale(lang, Map.of());
    }

    static AutoCloseable locale(String lang, Map<String, String> overrides) throws Exception {
        var field = I18n.class.getDeclaredField("state");
        field.setAccessible(true);
        var old = field.get(null);
        var ctor = field.getType().getDeclaredConstructor(Map.class, YamlConfiguration.class, String.class);
        ctor.setAccessible(true);
        var config = new YamlConfiguration();
        config.loadFromString(Files.readString(Path.of("src/main/resources/lang/" + lang + ".yml")));
        overrides.forEach(config::set);
        field.set(null, ctor.newInstance(Map.of(lang, config), config, lang));
        return () -> field.set(null, old);
    }
}
