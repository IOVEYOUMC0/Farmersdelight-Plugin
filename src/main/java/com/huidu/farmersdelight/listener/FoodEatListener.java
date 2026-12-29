package com.huidu.farmersdelight.listener;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.advancement.AdvancementManager;
import com.huidu.farmersdelight.api.event.FarmersDelightMealConsumedEvent;
import com.huidu.farmersdelight.api.food.FoodEffectInfo;
import com.huidu.farmersdelight.api.food.FoodRegistry;
import com.huidu.farmersdelight.statistics.TasteHistory;
import com.huidu.farmersdelight.effect.EffectManager;
import com.huidu.farmersdelight.util.Constants;
import com.huidu.farmersdelight.util.ItemUtils;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.inventory.ItemStack;

import java.util.EnumMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class FoodEatListener implements Listener {

    private enum BuffKind {
        COMFORT(Constants.DEFAULT_COMFORT_DURATION, "comfort"),
        NOURISHMENT(Constants.DEFAULT_NOURISHMENT_DURATION, "nourishment");

        final int defaultDuration;
        final String configPath;

        BuffKind(int defaultDuration, String configPath) {
            this.defaultDuration = defaultDuration;
            this.configPath = configPath;
        }
    }

    private final FarmersDelightPlugin plugin;
    // Food-to-duration mappings loaded from buff-config.yml.
    private final Map<BuffKind, Map<String, Integer>> configDurations = new EnumMap<>(BuffKind.class);
    // External food-to-duration mappings registered through the API and unaffected by /fd reload.
    private final Map<BuffKind, Map<String, Integer>> externalDurations = new EnumMap<>(BuffKind.class);
    private final Map<BuffKind, Boolean> enabled = new EnumMap<>(BuffKind.class);
    // Item tags that make a consumed stack part of the FarmersDelight meal family. The event reports those and
    // anything in the plugin's own namespace; addon items stay silent unless they carry one of these tags.
    private static final Set<String> MEAL_FAMILY_TAGS = Set.of(
            "farmersdelight:meals", "farmersdelight:snacks", "farmersdelight:drinks",
            "farmersdelight:sweets", "farmersdelight:pies", "farmersdelight:feasts", "farmersdelight:milk");

    public FoodEatListener(FarmersDelightPlugin plugin) {
        this.plugin = plugin;
        for (BuffKind kind : BuffKind.values()) {
            configDurations.put(kind, new ConcurrentHashMap<>());
            externalDurations.put(kind, new ConcurrentHashMap<>());
            enabled.put(kind, false);
        }
    }

    /**
     * Reads the food mappings from buff-config.yml. Kept out of the constructor so the handler can be built
     * without a live plugin (the registry's order is asserted by a test); the registration path calls this
     * immediately after construction.
     */
    public void loadLegacyFoodMappings() {
        for (BuffKind kind : BuffKind.values()) {
            Map<String, Integer> map = configDurations.get(kind);
            map.clear();

            ConfigurationSection section = plugin.getBuffConfigSection(kind.configPath);
            boolean foodEnabled = section != null && section.getBoolean("enabled", false);
            enabled.put(kind, foodEnabled);

            ConfigurationSection foodsSection = section != null ? section.getConfigurationSection("foods") : null;
            if (foodsSection != null) {
                for (String foodId : foodsSection.getKeys(false)) {
                    int duration = foodsSection.getInt(foodId + ".duration", kind.defaultDuration);
                    map.put(foodId, duration);
                }
            } else {
                // Flat food entries remain valid after the old root section is migrated.
                if (section != null) {
                    for (String foodId : section.getKeys(false)) {
                        if ("enabled".equalsIgnoreCase(foodId) || "foods".equalsIgnoreCase(foodId)) {
                            continue;
                        }
                        int duration = section.getInt(foodId + ".duration", kind.defaultDuration);
                        map.put(foodId, duration);
                    }
                }
            }
        }
    }

    public void reload() {
        loadLegacyFoodMappings();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerItemConsume(PlayerItemConsumeEvent event) {
        Player player = event.getPlayer();
        ItemStack item = event.getItem();

        if (item == null || item.getType().isAir()) return;

        String itemId = ItemUtils.resolveItemId(item);
        if (itemId == null) return;

        AdvancementManager advancementManager = plugin.getAdvancementManager();

        // Each distinct FD food awards one master_chef criterion on consume
        if (advancementManager != null && itemId.startsWith("farmersdelight:")) {
            advancementManager.awardCriteria(player, "master_chef", itemId.substring("farmersdelight:".length()));
        }

        for (BuffKind kind : BuffKind.values()) {
            Integer duration = externalDurations.get(kind).get(itemId);
            if (duration == null && enabled.get(kind)) {
                duration = configDurations.get(kind).get(itemId);
            }
            if (duration != null) {
                switch (kind) {
                    case COMFORT -> EffectManager.applyComfort(player, duration);
                    case NOURISHMENT -> EffectManager.applyNourishment(player, duration);
                }
            }
        }

        if (isMealFamily(itemId, item)) {
            Bukkit.getPluginManager().callEvent(new FarmersDelightMealConsumedEvent(player, itemId, item));
        } else if (TasteHistory.enabled() && plugin.foodInformation().tracks(itemId, item)) {
            TasteHistory.record(player.getUniqueId(), itemId, false);
        }
        if (TasteHistory.enabled()) plugin.foodInformation().onTaste(player, itemId);
    }

    private static boolean isMealFamily(String itemId, ItemStack item) {
        if (itemId != null && itemId.startsWith("farmersdelight:")) {
            return true;
        }
        for (String tag : ItemUtils.getItemTagIds(item)) {
            if (MEAL_FAMILY_TAGS.contains(tag)) {
                return true;
            }
        }
        return false;
    }

    public void registerComfortFood(String itemId, int durationSeconds) {
        registerFood(BuffKind.COMFORT, itemId, durationSeconds);
    }

    public void registerNourishmentFood(String itemId, int durationSeconds) {
        registerFood(BuffKind.NOURISHMENT, itemId, durationSeconds);
    }

    public void unregisterComfortFood(String itemId) {
        unregisterFood(BuffKind.COMFORT, itemId);
    }

    public void unregisterNourishmentFood(String itemId) {
        unregisterFood(BuffKind.NOURISHMENT, itemId);
    }

    private void registerFood(BuffKind kind, String itemId, int durationSeconds) {
        if (itemId != null && durationSeconds > 0) {
            externalDurations.get(kind).put(itemId, durationSeconds);
            FoodRegistry.refresh();
        }
    }

    private void unregisterFood(BuffKind kind, String itemId) {
        if (itemId != null) {
            if (externalDurations.get(kind).remove(itemId) != null) FoodRegistry.refresh();
        }
    }

    public List<FoodEffectInfo> descriptions(String id) {
        var effects = new ArrayList<FoodEffectInfo>();
        for (BuffKind kind : BuffKind.values()) {
            Integer duration = externalDurations.get(kind).get(id);
            if (duration == null && enabled.get(kind)) duration = configDurations.get(kind).get(id);
            if (duration != null && duration > 0) {
                effects.add(new FoodEffectInfo("farmersdelight:" + kind.configPath, 1,
                        duration > Integer.MAX_VALUE / 20 ? null : duration * 20, 1d, false));
            }
        }
        return List.copyOf(effects);
    }
}
