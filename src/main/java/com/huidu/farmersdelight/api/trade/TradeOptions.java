package com.huidu.farmersdelight.api.trade;

import java.util.Objects;

/** Optional merchant-recipe flags for a runtime-registered villager or wandering-trader trade. */
public record TradeOptions(int maxUses, int villagerXp, float priceMultiplier, double chance,
                           boolean experienceReward, boolean ignoreDiscounts, int demand) {

    public TradeOptions {
        if (maxUses <= 0) {
            throw new IllegalArgumentException("maxUses must be positive");
        }
        if (villagerXp < 0) {
            throw new IllegalArgumentException("villagerXp must be non-negative");
        }
        if (!Float.isFinite(priceMultiplier) || priceMultiplier < 0) {
            throw new IllegalArgumentException("priceMultiplier must be a non-negative finite number");
        }
        if (!Double.isFinite(chance) || chance < 0 || chance > 1) {
            throw new IllegalArgumentException("chance must be between 0 and 1");
        }
        if (demand < 0) {
            throw new IllegalArgumentException("demand must be non-negative");
        }
    }

    public static TradeOptions defaults() {
        return new TradeOptions(12, 1, 0.05f, 0.15, true, false, 0);
    }

    public TradeOptions withMaxUses(int value) {
        return new TradeOptions(value, villagerXp, priceMultiplier, chance, experienceReward, ignoreDiscounts, demand);
    }

    public TradeOptions withVillagerXp(int value) {
        return new TradeOptions(maxUses, value, priceMultiplier, chance, experienceReward, ignoreDiscounts, demand);
    }

    public TradeOptions withPriceMultiplier(float value) {
        return new TradeOptions(maxUses, villagerXp, value, chance, experienceReward, ignoreDiscounts, demand);
    }

    public TradeOptions withChance(double value) {
        return new TradeOptions(maxUses, villagerXp, priceMultiplier, value, experienceReward, ignoreDiscounts, demand);
    }

    public TradeOptions withExperienceReward(boolean value) {
        return new TradeOptions(maxUses, villagerXp, priceMultiplier, chance, value, ignoreDiscounts, demand);
    }

    public TradeOptions withIgnoreDiscounts(boolean value) {
        return new TradeOptions(maxUses, villagerXp, priceMultiplier, chance, experienceReward, value, demand);
    }

    public TradeOptions withDemand(int value) {
        return new TradeOptions(maxUses, villagerXp, priceMultiplier, chance, experienceReward, ignoreDiscounts, value);
    }

    public static boolean isValid(TradeOptions options) {
        try {
            Objects.requireNonNull(options);
            new TradeOptions(options.maxUses(), options.villagerXp(), options.priceMultiplier(),
                    options.chance(), options.experienceReward(), options.ignoreDiscounts(), options.demand());
            return true;
        } catch (IllegalArgumentException | NullPointerException exception) {
            return false;
        }
    }
}
