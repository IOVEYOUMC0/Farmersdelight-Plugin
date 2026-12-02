package com.huidu.farmersdelight.listener.worlddata;

import com.huidu.farmersdelight.listener.worlddata.WorldDataConfig.TradeOffer;
import com.huidu.farmersdelight.util.ItemUtils;
import org.bukkit.Keyed;
import org.bukkit.Material;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.Villager;
import org.bukkit.entity.WanderingTrader;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.VillagerAcquireTradeEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MerchantRecipe;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

public final class VillagerTradeListener implements Listener {

    @EventHandler(ignoreCancelled = true, priority = EventPriority.NORMAL)
    public void onAcquireTrade(VillagerAcquireTradeEvent event) {
        WorldDataConfig config = WorldDataConfig.get();
        AbstractVillager merchant = event.getEntity();
        // Addon-registered offers (via the api) are unioned in ALWAYS; only the config-driven offers are gated
        // on the world-data file enable flags, so disabling the built-in trades does not silently kill
        // addon trades too.
        List<TradeOffer> candidates = new ArrayList<>();

        if (merchant instanceof Villager villager) {
            String profession = professionPath(villager);
            int level = villager.getVillagerLevel();
            if (config.isVillagerTradesEnabled()) {
                candidates.addAll(config.villagerTradesFor(profession, level));
            }
            candidates.addAll(ExternalVillagerTrades.villagerTradesFor(profession, level));
        } else if (merchant instanceof WanderingTrader) {
            // Buying slots (item -> emerald) are left untouched so their direction is not flipped. The draw
            // count guard is version-dependent: older versions draw a separate rare listing after the count,
            // newer versions fill buying/uncommon/common pools from datapack trade sets.
            if (isBuyingOffer(event.getRecipe())) {
                return;
            }
            if (merchant.getRecipeCount() >= config.wanderingGenericTradeCount()) {
                return;
            }
            if (config.isWanderingTraderTradesEnabled()) {
                candidates.addAll(config.wanderingTrades());
            }
            candidates.addAll(ExternalVillagerTrades.wanderingTrades());
        } else {
            return;
        }

        if (candidates.isEmpty()) {
            return;
        }

        // Resolve the merchant's already-offered trade keys once and reuse them across both the weighted-sum
        // pass and the weighted-pick pass, instead of re-scanning all recipes for every candidate.
        Set<String> offeredKeys = offeredTradeKeys(merchant);

        // Roll against the total chance once, then choose a weighted result.
        // Independent rolls per candidate would compound the substitution probability.
        double total = 0.0D;
        for (TradeOffer offer : candidates) {
            if (!offeredKeys.contains(tradeKey(offer))) {
                total += offer.chance();
            }
        }
        if (total <= 0.0D) {
            return;
        }
        double roll = ThreadLocalRandom.current().nextDouble();
        if (roll >= total) {
            return;
        }
        double cursor = 0.0D;
        for (TradeOffer offer : candidates) {
            if (offeredKeys.contains(tradeKey(offer))) {
                continue;
            }
            cursor += offer.chance();
            if (roll < cursor) {
                MerchantRecipe recipe = buildRecipe(offer);
                if (recipe != null) {
                    event.setRecipe(recipe);
                }
                return;
            }
        }
    }

    private static String professionPath(Villager villager) {
        Villager.Profession profession = villager.getProfession();
        if (profession == null) {
            return null;
        }
        // Villager.Profession moved from an enum to a registry-backed type; going through Keyed keeps the id
        // lookup working on both shapes.
        return ((Keyed) profession).getKey().getKey().toLowerCase(Locale.ROOT);
    }

    private static boolean isBuyingOffer(MerchantRecipe recipe) {
        // Vanilla buying listings always pay out emeralds, so a result of emerald marks an item -> emerald
        // slot. Substituting it with a selling listing would flip the direction of that slot.
        ItemStack result = recipe.getResult();
        return result != null && result.getType() == Material.EMERALD;
    }

    private static Set<String> offeredTradeKeys(AbstractVillager merchant) {
        Set<String> keys = new HashSet<>();
        for (MerchantRecipe recipe : merchant.getRecipes()) {
            List<ItemStack> ingredients = recipe.getIngredients();
            if (ingredients.isEmpty()) {
                continue;
            }
            StringBuilder ingredientKey = new StringBuilder();
            boolean complete = true;
            for (ItemStack ingredient : ingredients) {
                String ingredientId = ItemUtils.resolveItemId(ingredient);
                if (ingredientId == null) {
                    complete = false;
                    break;
                }
                if (!ingredientKey.isEmpty()) {
                    ingredientKey.append('\u0001');
                }
                ingredientKey.append(ingredientId);
            }
            String resultId = ItemUtils.resolveItemId(recipe.getResult());
            if (complete && resultId != null) {
                keys.add(ingredientKey + "\u0000" + resultId);
            }
        }
        return keys;
    }

    private static String tradeKey(TradeOffer offer) {
        String ingredients = offer.hasAdditionalIngredient()
                ? offer.ingredient() + '\u0001' + offer.additionalIngredient()
                : offer.ingredient();
        return ingredients + '\u0000' + offer.result();
    }

    private static MerchantRecipe buildRecipe(TradeOffer offer) {
        ItemStack result = ItemUtils.createItem(offer.result());
        ItemStack ingredient = ItemUtils.createItem(offer.ingredient());
        if (result == null || ingredient == null) {
            return null;
        }
        ItemStack additional = null;
        if (offer.hasAdditionalIngredient()) {
            additional = ItemUtils.createItem(offer.additionalIngredient());
            if (additional == null) {
                return null;
            }
            additional.setAmount(offer.additionalIngredientAmount());
        }
        result.setAmount(offer.resultAmount());
        ingredient.setAmount(offer.ingredientAmount());
        MerchantRecipe recipe = new MerchantRecipe(result, 0, offer.maxUses(), offer.experienceReward(),
                offer.villagerXp(), offer.priceMultiplier());
        recipe.setDemand(offer.demand());
        recipe.setIgnoreDiscounts(offer.ignoreDiscounts());
        recipe.addIngredient(ingredient);
        if (additional != null) {
            recipe.addIngredient(additional);
        }
        return recipe;
    }
}
