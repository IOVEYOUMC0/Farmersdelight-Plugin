package com.huidu.farmersdelight.listener.worlddata;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.listener.worlddata.WorldDataConfig.TradeOffer;
import com.huidu.farmersdelight.pack.PackSection;
import com.huidu.farmersdelight.pack.PackSections;
import com.huidu.farmersdelight.util.ItemUtils;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/** Reads optional villager trades from the farmersdelight_villager_trades pack section. */
public final class AddonVillagerTradesPackLoader {

    private static final Set<String> PACK_TRADE_IDS = new LinkedHashSet<>();

    private AddonVillagerTradesPackLoader() {
    }

    public static synchronized void reload(FarmersDelightPlugin plugin) {
        Set<String> next = new LinkedHashSet<>();
        int loaded = 0;
        for (PackSections.Section section : plugin.packSectionsOf(PackSection.TRADES)) {
            YamlConfiguration yaml = section.yaml();
            if (yaml == null) {
                continue;
            }
            ConfigurationSection root = yaml.getConfigurationSection(PackSection.TRADES.rootKey());
            if (root == null) {
                plugin.getLogger().warning("Invalid villager_trades config at " + section.source()
                        + ": missing '" + PackSection.TRADES.rootKey() + "' section");
                continue;
            }
            for (String entryId : root.getKeys(false)) {
                ConfigurationSection entry = root.getConfigurationSection(entryId);
                if (entry == null) {
                    plugin.getLogger().warning("Invalid villager_trades config at " + section.source()
                            + ": " + PackSection.TRADES.rootKey() + "." + entryId + " must be a section");
                    continue;
                }
                TradeOffer offer = parse(plugin, section.source(), entryId, entry);
                if (offer == null) {
                    continue;
                }
                String id = entryId.contains(":") ? entryId : section.namespace() + ":" + entryId;
                boolean replacingOwn = PACK_TRADE_IDS.contains(id);
                if (!replacingOwn && ExternalVillagerTrades.isRegistered(id)) {
                    plugin.getLogger().warning("Villager trade id '" + id + "' is already registered by "
                            + "another addon; the CE pack entry from " + section.source() + " was skipped");
                    continue;
                }
                if (ExternalVillagerTrades.register(id, offer)) {
                    next.add(id);
                    loaded++;
                }
            }
        }
        for (String old : PACK_TRADE_IDS) {
            if (!next.contains(old)) {
                ExternalVillagerTrades.unregister(old);
            }
        }
        PACK_TRADE_IDS.clear();
        PACK_TRADE_IDS.addAll(next);
        if (loaded > 0) {
            plugin.getLogger().info("Loaded " + loaded + " villager trade(s) from CraftEngine pack sections.");
        }
    }

    private static TradeOffer parse(FarmersDelightPlugin plugin, String source, String id,
                                    ConfigurationSection section) {
        String progress = PackSection.TRADES.rootKey() + "." + id;
        String profession = section.getString("profession");
        int level = section.getInt("level", 1);
        if (profession != null && !profession.isBlank()) {
            profession = profession.trim().toLowerCase(Locale.ROOT);
            if (level < 1 || level > 5) {
                plugin.getLogger().warning("Invalid villager trade at " + source + ": " + progress
                        + ".level must be between 1 and 5");
                return null;
            }
            NamespacedKey professionKey = profession.contains(":")
                    ? NamespacedKey.fromString(profession)
                    : NamespacedKey.minecraft(profession);
            if (professionKey == null || Registry.VILLAGER_PROFESSION.get(professionKey) == null) {
                plugin.getLogger().warning("Invalid villager trade at " + source + ": " + progress
                        + ".profession '" + profession + "' is not a registered villager profession");
                return null;
            }
        } else {
            profession = null;
            level = 0;
        }
        String ingredient = section.getString("ingredient");
        String result = section.getString("result");
        if (ingredient == null || ingredient.isBlank() || result == null || result.isBlank()) {
            plugin.getLogger().warning("Invalid villager trade at " + source + ": " + progress
                    + " needs non-empty ingredient and result item ids");
            return null;
        }
        if (ItemUtils.createItem(ingredient) == null) {
            plugin.getLogger().warning("Invalid villager trade at " + source + ": " + progress
                    + ".ingredient '" + ingredient + "' is not a loaded item");
            return null;
        }
        if (ItemUtils.createItem(result) == null) {
            plugin.getLogger().warning("Invalid villager trade at " + source + ": " + progress
                    + ".result '" + result + "' is not a loaded item");
            return null;
        }
        String additionalIngredient = section.getString("additional-ingredient");
        int additionalIngredientAmount = 0;
        if (additionalIngredient != null && !additionalIngredient.isBlank()) {
            additionalIngredient = additionalIngredient.trim();
            additionalIngredientAmount = section.getInt("additional-ingredient-amount", 1);
            if (additionalIngredientAmount <= 0) {
                plugin.getLogger().warning("Invalid villager trade at " + source + ": " + progress
                        + ".additional-ingredient-amount must be positive");
                return null;
            }
            if (ItemUtils.createItem(additionalIngredient) == null) {
                plugin.getLogger().warning("Invalid villager trade at " + source + ": " + progress
                        + ".additional-ingredient '" + additionalIngredient + "' is not a loaded item");
                return null;
            }
        } else {
            additionalIngredient = null;
            additionalIngredientAmount = 0;
        }
        int ingredientAmount = section.getInt("ingredient-amount", 1);
        int resultAmount = section.getInt("result-amount", 1);
        int maxUses = section.getInt("max-uses", 12);
        int xp = section.getInt("xp", 1);
        double priceMultiplier = section.getDouble("price-multiplier", 0.05D);
        double chance = section.getDouble("chance", 0.15D);
        boolean experienceReward = section.getBoolean("experience-reward", true);
        boolean ignoreDiscounts = section.getBoolean("ignore-discounts", false);
        int demand = section.getInt("demand", 0);
        if (ingredientAmount <= 0 || resultAmount <= 0 || maxUses <= 0 || xp < 0) {
            plugin.getLogger().warning("Invalid villager trade at " + source + ": " + progress
                    + " has a non-positive amount or a negative xp value");
            return null;
        }
        if (priceMultiplier < 0 || !Double.isFinite(priceMultiplier)) {
            plugin.getLogger().warning("Invalid villager trade at " + source + ": " + progress
                    + ".price-multiplier must be a non-negative finite number");
            return null;
        }
        if (!Double.isFinite(chance) || chance < 0 || chance > 1) {
            plugin.getLogger().warning("Invalid villager trade at " + source + ": " + progress
                    + ".chance must be between 0 and 1");
            return null;
        }
        if (demand < 0) {
            plugin.getLogger().warning("Invalid villager trade at " + source + ": " + progress
                    + ".demand must be non-negative");
            return null;
        }
        return new TradeOffer(profession, level, ingredient.trim(), ingredientAmount,
                additionalIngredient, additionalIngredientAmount,
                result.trim(), resultAmount, maxUses, xp, (float) priceMultiplier, chance,
                experienceReward, ignoreDiscounts, demand);
    }
}
