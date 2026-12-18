package com.huidu.farmersdelight.api.statistics;

import com.huidu.farmersdelight.api.content.ContentId;

import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

import static java.util.Map.entry;

/**
 * Immutable description of a cumulative metric. The name key can be resolved by the provider's
 * language system. An empty name key means consumers should display the statistic ID.
 * Units and detail kinds describe the stored value and do not convert or filter queries.
 */
public record StatisticInfo(String key, String nameKey, Category category, Unit unit, DetailKind detailKind,
                            boolean supportsPlayers) {
    public enum Category { COOKING, FARMING, FISHING, CONSUMPTION, PROGRESSION, CUSTOM }

    /** MILLI_XP counts thousandths of base cooking XP. MILLIBUCKET counts fluid volume in mB. */
    public enum Unit { ITEMS, SERVINGS, ACTIONS, MILLI_XP, MILLIBUCKET, COUNT }

    public enum DetailKind { NONE, ITEM, FLUID, BUFF, SOURCE, RECIPE_TYPE, CUSTOM }

    private static final Pattern NAME = Pattern.compile("[a-zA-Z0-9_./:-]{0,256}");

    public StatisticInfo {
        if (key == null || key.length() > 128 || !key.equals(key.trim())) {
            throw new IllegalArgumentException("Invalid statistic ID");
        }
        ContentId.parse(key);
        if (nameKey == null || !NAME.matcher(nameKey).matches()) {
            throw new IllegalArgumentException("Invalid statistic name key");
        }
        Objects.requireNonNull(category);
        Objects.requireNonNull(unit);
        Objects.requireNonNull(detailKind);
    }

    static final Map<String, StatisticInfo> BUILT_INS = Map.ofEntries(
            metric("farmersdelight:cooking_pot", Category.COOKING, Unit.SERVINGS, DetailKind.ITEM, false),
            metric("farmersdelight:cooking_pot_taken", Category.COOKING, Unit.SERVINGS, DetailKind.ITEM, true),
            metric("farmersdelight:cutting_board", Category.COOKING, Unit.ACTIONS, DetailKind.NONE, true),
            metric("farmersdelight:skillet", Category.COOKING, Unit.ITEMS, DetailKind.ITEM, true),
            metric("farmersdelight:stove", Category.COOKING, Unit.ITEMS, DetailKind.ITEM, true),
            metric("farmersdelight:crops_harvested", Category.FARMING, Unit.ACTIONS, DetailKind.NONE, true),
            metric("farmersdelight:food_consumed", Category.CONSUMPTION, Unit.ACTIONS, DetailKind.ITEM, true),
            metric("farmersdelight:buff_gained", Category.CONSUMPTION, Unit.ACTIONS, DetailKind.BUFF, true),
            metric("farmersdelight:cooking_xp_milli", Category.PROGRESSION, Unit.MILLI_XP, DetailKind.SOURCE, true),
            metric("farmersdelight:recipes_unlocked", Category.PROGRESSION, Unit.ACTIONS, DetailKind.RECIPE_TYPE, true));

    private static final Map<String, StatisticInfo> ADDONS = Map.ofEntries(
            metric("barbequesdelight:grilled", Category.COOKING, Unit.ITEMS, DetailKind.ITEM, false),
            metric("brewinandchewin:fermented", Category.COOKING, Unit.ITEMS, DetailKind.ITEM, false),
            metric("brewinandchewin:fermented_mb", Category.COOKING, Unit.MILLIBUCKET, DetailKind.FLUID, false),
            metric("crabbersdelight:fish_caught", Category.FISHING, Unit.ITEMS, DetailKind.ITEM, false),
            metric("crabbersdelight:worms_produced", Category.FISHING, Unit.ITEMS, DetailKind.ITEM, false),
            metric("fruitsdelight:jam_made", Category.COOKING, Unit.SERVINGS, DetailKind.ITEM, false),
            metric("villagersdelight:crops_harvested", Category.FARMING, Unit.ACTIONS, DetailKind.NONE, false));

    private static Map.Entry<String, StatisticInfo> metric(String key, Category category, Unit unit,
                                                           DetailKind detail, boolean players) {
        return entry(key, new StatisticInfo(key, "statistics.metrics." + key.replace(':', '.'),
                category, unit, detail, players));
    }

    static StatisticInfo defaults(String key, boolean players) {
        if (!players && key != null) {
            var known = ADDONS.get(key);
            if (known != null) return known;
        }
        return new StatisticInfo(key, "", Category.CUSTOM, Unit.COUNT, DetailKind.CUSTOM, players);
    }
}
