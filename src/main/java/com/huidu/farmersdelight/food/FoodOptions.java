package com.huidu.farmersdelight.food;

import com.huidu.farmersdelight.api.food.FoodEffectInfo;
import com.huidu.farmersdelight.api.food.FoodProfile;
import com.huidu.farmersdelight.api.food.FoodRegistry;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.util.compat.CraftEnginePackets;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

record FoodOptions(boolean info, boolean collection, boolean effects, boolean tasting, Locked locked, Icons icons, int batch,
                   Map<String, FoodRegistry.Category> categories, Map<String, Override> overrides) {
    enum Locked { HIDDEN, UNKNOWN, NO_RECIPE, FULL }
    enum Icons {
        AUTO, VANILLA, PACK;
        boolean usePack(Player viewer) {
            return usePack(viewer, CraftEnginePackets::hasBedrockExtension);
        }

        boolean usePack(Player viewer, Predicate<Player> bedrockExtension) {
            return this == PACK || this == AUTO && (viewer.hasResourcePack() || bedrockExtension.test(viewer));
        }
    }
    record Override(FoodProfile profile, boolean replaceEffects) {}
    static final FoodOptions OFF = new FoodOptions(false, false, false, false, Locked.NO_RECIPE, Icons.AUTO, 32, Map.of(), Map.of());

    boolean active() { return info || collection || effects; }

    static FoodOptions read(ConfigurationSection config) {
        boolean info = config.getBoolean("food-information.enabled", true);
        boolean collection = config.getBoolean("food-collection.enabled", false);
        boolean effects = config.getBoolean("food-effects-browser.enabled", true);
        Locked locked;
        try {
            locked = Locked.valueOf(config.getString("food-collection.locked", "NO_RECIPE").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            locked = Locked.HIDDEN;
            bad("food-collection.locked");
        }
        Icons icons;
        try {
            icons = Icons.valueOf(config.getString("food-information.icon-mode", "AUTO").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            icons = Icons.AUTO;
            bad("food-information.icon-mode");
        }
        if (!(info || collection || effects)) {
            return new FoodOptions(false, false, false, false, Locked.NO_RECIPE, icons, 32, Map.of(), Map.of());
        }
        var categories = new LinkedHashMap<String, FoodRegistry.Category>();
        for (var row : config.getMapList("food-information.categories")) {
            try {
                var category = new FoodRegistry.Category(required(row, "id"), required(row, "name"));
                categories.put(category.id(), category);
            } catch (IllegalArgumentException invalid) {
                bad("food-information.categories");
            }
        }
        var overrides = new LinkedHashMap<String, Override>();
        for (var row : config.getMapList("food-information.overrides")) {
            try {
                var override = parse(row);
                overrides.put(override.profile.id(), override);
            } catch (IllegalArgumentException invalid) {
                bad("food-information.overrides");
            }
        }
        return new FoodOptions(info, collection, effects,
                collection && config.getBoolean("food-collection.track-consumption", true), locked, icons,
                Math.clamp(config.getInt("food-information.index-items-per-tick", 32), 1, 128),
                Map.copyOf(categories), Map.copyOf(overrides));
    }

    private static void bad(String path) { I18n.logWarning("food.invalid", "path", path); }

    static Override parse(Map<?, ?> row) {
        var effects = new ArrayList<FoodEffectInfo>();
        if (row.containsKey("effects")) {
            if (!(row.get("effects") instanceof List<?> entries)) throw new IllegalArgumentException();
            for (Object entry : entries) {
                if (!(entry instanceof Map<?, ?> effect)) throw new IllegalArgumentException();
                effects.add(new FoodEffectInfo(required(effect, "id"), integer(effect, "level"),
                        integer(effect, "duration-ticks"), decimal(effect, "probability"),
                        Boolean.TRUE.equals(bool(effect, "conditional"))));
            }
        }
        return new Override(new FoodProfile(required(row, "id"), text(row, "addon"), text(row, "name"),
                text(row, "icon"), text(row, "category"), integer(row, "nutrition"), decimal(row, "saturation"),
                decimal(row, "seconds"), bool(row, "always-edible"), text(row, "remainder"), effects,
                text(row, "description"), Set.of(), List.of(), bool(row, "listed"), bool(row, "tracked")),
                row.containsKey("effects"));
    }

    private static String text(Map<?, ?> row, String key) {
        if (!row.containsKey(key)) return null;
        return required(row, key);
    }

    private static String required(Map<?, ?> row, String key) {
        if (row.get(key) instanceof String value && !value.isBlank()) return value;
        throw new IllegalArgumentException(key);
    }

    private static Boolean bool(Map<?, ?> row, String key) {
        if (!row.containsKey(key)) return null;
        if (row.get(key) instanceof Boolean value) return value;
        throw new IllegalArgumentException(key);
    }

    private static Double decimal(Map<?, ?> row, String key) {
        if (!row.containsKey(key)) return null;
        if (row.get(key) instanceof Number value) return value.doubleValue();
        throw new IllegalArgumentException(key);
    }

    private static Integer integer(Map<?, ?> row, String key) {
        Double value = decimal(row, key);
        if (value == null) return null;
        if (value != value.intValue()) throw new IllegalArgumentException(key);
        return value.intValue();
    }
}
