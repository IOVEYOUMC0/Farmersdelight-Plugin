package com.huidu.farmersdelight.api.loot;

import com.huidu.farmersdelight.api.PluginAccess;
import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.loot.KnifeDropHandler;
import com.huidu.farmersdelight.loot.KnifeDropRule;
import org.bukkit.plugin.Plugin;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Registers one external rule per entity type. Owned rules can be updated or removed only through
 * the overloads that receive the same plugin instance. Legacy overloads operate on unowned rules.
 */
public final class FarmersDelightKnifeDrops {

    private FarmersDelightKnifeDrops() {
    }

    public static boolean register(String entityType, String normalItemId, String burningItemId,
                                   double chance, double lootingMultiplier,
                                   List<String> toolItems, List<String> toolTags) {
        return registerRule(null, entityType, normalItemId, burningItemId, chance, lootingMultiplier,
                toolItems, toolTags);
    }

    public static boolean register(Plugin owner, String entityType, String normalItemId, String burningItemId,
                                   double chance, double lootingMultiplier,
                                   List<String> toolItems, List<String> toolTags) {
        return owner != null && registerRule(owner, entityType, normalItemId, burningItemId, chance,
                lootingMultiplier, toolItems, toolTags);
    }

    private static boolean registerRule(Plugin owner, String entityType, String normalItemId, String burningItemId,
                                        double chance, double lootingMultiplier,
                                        List<String> toolItems, List<String> toolTags) {
        KnifeDropHandler handler = handler();
        if (handler == null || entityType == null || entityType.isBlank()) {
            return false;
        }
        String type = entityType.trim().toLowerCase(Locale.ROOT);
        return handler.registerExternalDropRule(owner, type, new KnifeDropRule(
                type, normalItemId, burningItemId, chance, lootingMultiplier,
                toolItems == null ? List.of() : List.copyOf(toolItems),
                toolTags == null ? List.of() : List.copyOf(toolTags)));
    }

    public static boolean register(Plugin owner, String entityType, String normalItemId, String burningItemId,
                                   double chance, double lootingMultiplier) {
        return register(owner, entityType, normalItemId, burningItemId, chance, lootingMultiplier, null, null);
    }

    public static boolean register(String entityType, String normalItemId, String burningItemId,
                                   double chance, double lootingMultiplier) {
        return register(entityType, normalItemId, burningItemId, chance, lootingMultiplier, null, null);
    }

    public static boolean unregister(String entityType) {
        KnifeDropHandler handler = handler();
        return handler != null && entityType != null
                && handler.unregisterExternalDropRule(entityType.trim().toLowerCase(Locale.ROOT));
    }

    public static boolean unregister(Plugin owner, String entityType) {
        KnifeDropHandler handler = handler();
        return owner != null && handler != null && entityType != null
                && handler.unregisterExternalDropRule(owner, entityType.trim().toLowerCase(Locale.ROOT));
    }

    public static Set<String> entityTypesWithRules() {
        KnifeDropHandler handler = handler();
        return handler == null ? Set.of() : handler.getDropRules().keySet();
    }

    public static boolean hasRule(String entityType) {
        KnifeDropHandler handler = handler();
        return handler != null && entityType != null
                && handler.hasDropRule(entityType.trim().toLowerCase(Locale.ROOT));
    }

    private static KnifeDropHandler handler() {
        FarmersDelightPlugin plugin = PluginAccess.pluginOrNull();
        if (plugin == null) {
            return null;
        }
        return plugin.getKnifeDrops();
    }
}
