package com.huidu.farmersdelight.api.trade;

import com.huidu.farmersdelight.api.PluginAccess;
import com.huidu.farmersdelight.listener.worlddata.ExternalVillagerTrades;
import com.huidu.farmersdelight.listener.worlddata.WorldDataConfig;

import java.util.Locale;
import java.util.Set;

/**
 * Register custom villager and wandering-trader trades from an addon. FarmersDelight already gates and applies
 * trades through its VillagerAcquireTradeEvent listener (profession + level, one weighted substitution roll,
 * de-duplication, Folia-correct application, and persistence in the villager's entity data); this facade lets
 * an addon feed offers into that same machinery without touching FarmersDelight internals or the event itself.
 */
public final class FarmersDelightVillagerTrades {

    private FarmersDelightVillagerTrades() {
    }

    /**
     * Register a profession villager trade. profession is a profession id path ("butcher", "farmer", ...);
     * level is the villager level pool 1 (Novice) .. 5 (Master); chance is this trade's substitution share of
     * that pool (the pool is rolled once, so shares add up rather than compounding). Returns false if
     * FarmersDelight is unavailable or the arguments are invalid.
     */
    public static boolean registerVillagerTrade(String id, String profession, int level,
                                                String ingredient, int ingredientAmount,
                                                String result, int resultAmount,
                                                int maxUses, int villagerXp, float priceMultiplier, double chance) {
        return registerVillagerTrade(id, profession, level, ingredient, ingredientAmount,
                null, 0, result, resultAmount, maxUses, villagerXp, priceMultiplier, chance);
    }

    /** Two-ingredient form; a blank id or non-positive amount omits the second ingredient. */
    public static boolean registerVillagerTrade(String id, String profession, int level,
                                                String ingredient, int ingredientAmount,
                                                String additionalIngredient, int additionalIngredientAmount,
                                                String result, int resultAmount,
                                                int maxUses, int villagerXp, float priceMultiplier, double chance) {
        if (!available() || profession == null || profession.isBlank()) {
            return false;
        }
        return ExternalVillagerTrades.register(id, new WorldDataConfig.TradeOffer(
                profession.trim().toLowerCase(Locale.ROOT), level,
                ingredient, ingredientAmount, additionalIngredient, additionalIngredientAmount,
                result, resultAmount, maxUses, villagerXp, priceMultiplier, chance));
    }

    /**
     * Register a wandering-trader trade (no profession or level). chance is this trade's substitution share of
     * the wandering trader's generic offer pool.
     */
    public static boolean registerWanderingTrade(String id, String ingredient, int ingredientAmount,
                                                 String result, int resultAmount,
                                                 int maxUses, int villagerXp, float priceMultiplier, double chance) {
        return registerWanderingTrade(id, ingredient, ingredientAmount, null, 0,
                result, resultAmount, maxUses, villagerXp, priceMultiplier, chance);
    }

    /** Two-ingredient form of the wandering-trader registration above. */
    public static boolean registerWanderingTrade(String id, String ingredient, int ingredientAmount,
                                                 String additionalIngredient, int additionalIngredientAmount,
                                                 String result, int resultAmount,
                                                 int maxUses, int villagerXp, float priceMultiplier, double chance) {
        if (!available()) {
            return false;
        }
        return ExternalVillagerTrades.register(id, new WorldDataConfig.TradeOffer(
                null, 0, ingredient, ingredientAmount, additionalIngredient, additionalIngredientAmount,
                result, resultAmount, maxUses, villagerXp, priceMultiplier, chance));
    }

    /** Profession trade with optional merchant flags; returns false when unavailable or invalid. */
    public static boolean registerVillagerTrade(String id, String profession, int level,
                                                String ingredient, int ingredientAmount,
                                                String additionalIngredient, int additionalIngredientAmount,
                                                String result, int resultAmount,
                                                TradeOptions options) {
        if (!available() || profession == null || profession.isBlank()
                || options == null || !TradeOptions.isValid(options)) {
            return false;
        }
        return ExternalVillagerTrades.register(id, new WorldDataConfig.TradeOffer(
                profession.trim().toLowerCase(Locale.ROOT), level,
                ingredient, ingredientAmount, additionalIngredient, additionalIngredientAmount,
                result, resultAmount, options.maxUses(), options.villagerXp(),
                options.priceMultiplier(), options.chance(), options.experienceReward(),
                options.ignoreDiscounts(), options.demand()));
    }

    /** Wandering-trader trade with optional merchant flags. */
    public static boolean registerWanderingTrade(String id, String ingredient, int ingredientAmount,
                                                 String additionalIngredient, int additionalIngredientAmount,
                                                 String result, int resultAmount,
                                                 TradeOptions options) {
        if (!available() || options == null || !TradeOptions.isValid(options)) {
            return false;
        }
        return ExternalVillagerTrades.register(id, new WorldDataConfig.TradeOffer(
                null, 0, ingredient, ingredientAmount, additionalIngredient, additionalIngredientAmount,
                result, resultAmount, options.maxUses(), options.villagerXp(),
                options.priceMultiplier(), options.chance(), options.experienceReward(),
                options.ignoreDiscounts(), options.demand()));
    }

    public static boolean unregister(String id) {
        return available() && ExternalVillagerTrades.unregister(id);
    }

    public static boolean isRegistered(String id) {
        return available() && ExternalVillagerTrades.isRegistered(id);
    }

    public static Set<String> registeredIds() {
        return available() ? ExternalVillagerTrades.ids() : Set.of();
    }

    private static boolean available() {
        return PluginAccess.isAvailable();
    }
}
