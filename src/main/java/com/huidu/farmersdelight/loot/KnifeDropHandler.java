package com.huidu.farmersdelight.loot;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.advancement.AdvancementManager;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.util.Constants;
import com.huidu.farmersdelight.util.ItemUtils;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Ageable;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Extra knife drops for rules an addon registers at runtime through FarmersDelightKnifeDrops.
 */
public class KnifeDropHandler implements Listener {

    private final FarmersDelightPlugin plugin;
    // Registered while the server runs (an addon's onEnable) and read on arbitrary Folia region threads
    // (a mob can die anywhere), so the map is concurrent and never rebuilt wholesale.
    private final Map<String, Registration> externalRules = new ConcurrentHashMap<>();

    private record Registration(Plugin owner, KnifeDropRule rule) {}

    public KnifeDropHandler(FarmersDelightPlugin plugin) {
        this.plugin = plugin;
    }

    public int getDropRuleCount() {
        return externalRules.size();
    }

    // NORMAL rather than HIGHEST so loot / quest / economy plugins at HIGH and HIGHEST still see the knife drop.
    // The drop is added to event.getDrops() rather than spawned directly, which is what makes it visible: every
    // entry still in that list when the event returns is what actually spawns.
    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onEntityDeath(EntityDeathEvent event) {
        if (!FarmersDelightPlugin.isEnabled0()) return;

        var entity = event.getEntity();
        Player killer = entity.getKiller();

        if (killer == null) return;

        if (entity instanceof Ageable ageable && !ageable.isAdult()) {
            return;
        }

        String entityKey = entity.getType().name().toLowerCase(Locale.ROOT);
        Registration registration = externalRules.get(entityKey);
        KnifeDropRule rule = registration == null ? null : registration.rule();
        if (rule == null) return;

        ItemStack mainHand = killer.getInventory().getItemInMainHand();
        if (!isDropTool(mainHand, rule)) return;

        int lootingLevel = getLootingLevel(mainHand);
        double finalChance = Math.min(1.0, rule.getBaseChance() + (lootingLevel * rule.getLootingMultiplier()));

        if (ThreadLocalRandom.current().nextDouble() > finalChance) return;

        boolean isBurning = entity.getFireTicks() > 0 || BurningDeathTracker.wasBurning(entity);
        String itemId;

        if (isBurning && rule.getBurningItem() != null) {
            itemId = rule.getBurningItem();
        } else {
            itemId = rule.getNormalItem();
        }
        if (ItemUtils.isEmptyItemId(itemId)) {
            return;
        }

        ItemStack dropItem = createItem(itemId);
        if (dropItem != null) {
            event.getDrops().add(dropItem);

            // When a ham item actually drops, trigger the ham-related advancement.
            if (isHamItem(itemId)) {
                AdvancementManager advancementManager = plugin.getAdvancementManager();
                if (advancementManager != null) {
                    advancementManager.award(killer, "get_ham");
                }
            }

            if (plugin.isDebugEnabled()) {
                I18n.logInfo("knife.dropped",
                        "item", itemId,
                        "entity", entity.getType().name(),
                        "location", entity.getLocation());
            }
        }
    }

    // Checks whether the configured drop is a ham variant.
    private boolean isHamItem(String itemId) {
        if (itemId == null) return false;
        String id = itemId.toLowerCase(Locale.ROOT);
        return id.equals(Constants.ITEM_HAM)
                || id.equals(Constants.ITEM_SMOKED_HAM)
                || id.equals(Constants.ITEM_HONEY_GLAZED_HAM);
    }

    // A rule that names its own tools keeps them; one that does not wants the plugin-wide knife definition,
    // which is the same check the pack rules use, so an addon rule and a pack rule agree on what a knife is.
    private boolean isDropTool(ItemStack item, KnifeDropRule rule) {
        if (rule != null && rule.hasToolMatchers()) {
            return matchesDropTool(item, rule.getToolItems(), rule.getToolTags());
        }
        return item != null && !item.getType().isAir() && plugin.isKnife(item);
    }

    private boolean matchesDropTool(ItemStack item, List<String> toolItems, List<String> toolTags) {
        if (item == null || item.getType() == Material.AIR) return false;

        for (String toolItem : toolItems) {
            if (ItemUtils.matchesItemId(item, toolItem)) {
                return true;
            }
        }

        for (String toolTag : toolTags) {
            try {
                if (ItemUtils.matchesCustomOrVanillaTag(item, toolTag)) {
                    return true;
                }
            } catch (Exception ignored) {
            }
        }

        return false;
    }

    private int getLootingLevel(ItemStack tool) {
        if (tool == null || tool.getType().isAir()) return 0;

        ItemMeta meta = tool.getItemMeta();
        if (meta == null) return 0;

        return meta.getEnchantLevel(Enchantment.LOOTING);
    }

    private ItemStack createItem(String itemId) {
        if (ItemUtils.isEmptyItemId(itemId)) {
            return null;
        }
        if (!ItemUtils.isValidItemId(itemId)) {
            I18n.logWarning("knife.invalid_item_id", "id", itemId);
            return null;
        }
        return ItemUtils.createItem(itemId);
    }

    public void registerExternalDropRule(String entityType, KnifeDropRule rule) {
        registerExternalDropRule(null, entityType, rule);
    }

    public synchronized boolean registerExternalDropRule(Plugin owner, String entityType, KnifeDropRule rule) {
        if (entityType == null || rule == null) {
            return false;
        }
        String key = entityType.toLowerCase(Locale.ROOT);
        Registration existing = externalRules.get(key);
        if (existing != null && existing.owner() != owner) {
            return false;
        }
        externalRules.put(key, new Registration(owner, rule));
        return true;
    }

    public boolean unregisterExternalDropRule(String entityType) {
        return unregisterExternalDropRule(null, entityType);
    }

    public synchronized boolean unregisterExternalDropRule(Plugin owner, String entityType) {
        if (entityType == null) {
            return false;
        }
        String key = entityType.toLowerCase(Locale.ROOT);
        Registration existing = externalRules.get(key);
        if (existing == null || existing.owner() != owner) {
            return false;
        }
        externalRules.remove(key);
        return true;
    }

    public Map<String, KnifeDropRule> getDropRules() {
        Map<String, KnifeDropRule> rules = new HashMap<>();
        externalRules.forEach((key, registration) -> rules.put(key, registration.rule()));
        return Map.copyOf(rules);
    }

    public boolean hasDropRule(String entityType) {
        return externalRules.containsKey(entityType);
    }
}
