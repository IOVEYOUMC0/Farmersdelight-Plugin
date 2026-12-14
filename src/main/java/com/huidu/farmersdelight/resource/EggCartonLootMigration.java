package com.huidu.farmersdelight.resource;

import com.huidu.farmersdelight.util.yaml.BukkitYamlValueWriter;
import com.huidu.farmersdelight.util.yaml.YamlFileTransaction;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

final class EggCartonLootMigration {

    private static final List<String> TEMPLATE_PATH = List.of(
            "block", "farmersdelight:egg_carton", "template");
    private static final String DUPLICATE_TEMPLATE = "farmersdelight:block_loot_template";

    private EggCartonLootMigration() {
    }

    static int apply(Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            return 0;
        }
        YamlConfiguration installed = new YamlConfiguration();
        try {
            installed.load(file.toFile());
        } catch (InvalidConfigurationException failure) {
            throw new IOException(file + " contains invalid YAML", failure);
        }
        Object initial = installed.get("block.farmersdelight:egg_carton.template");
        if (!containsDuplicateTemplate(initial)) {
            return 0;
        }
        var update = new YamlFileTransaction.UpdateValue(TEMPLATE_PATH, text -> {
            YamlConfiguration current = new YamlConfiguration();
            try {
                current.loadFromString(text);
            } catch (InvalidConfigurationException failure) {
                throw new IllegalArgumentException("Invalid installed CraftEngine blocks.yml", failure);
            }
            Object raw = current.get("block.farmersdelight:egg_carton.template");
            if (raw instanceof String scalar) {
                return DUPLICATE_TEMPLATE.equals(scalar) ? null : scalar;
            }
            if (!(raw instanceof List<?> list)) {
                return raw;
            }
            List<Object> retained = new ArrayList<>(list);
            retained.remove(DUPLICATE_TEMPLATE);
            return retained.isEmpty() ? null : retained;
        });
        var result = YamlFileTransaction.apply(file, List.of(update), BukkitYamlValueWriter.INSTANCE, null);
        if (!result.written()) {
            throw new IOException(file + ": " + result.reason());
        }
        return 1;
    }

    private static boolean containsDuplicateTemplate(Object value) {
        return DUPLICATE_TEMPLATE.equals(value)
                || value instanceof List<?> list && list.contains(DUPLICATE_TEMPLATE);
    }
}
