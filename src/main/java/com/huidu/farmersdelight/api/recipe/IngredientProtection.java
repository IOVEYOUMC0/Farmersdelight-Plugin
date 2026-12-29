package com.huidu.farmersdelight.api.recipe;

import com.huidu.farmersdelight.api.content.ContentId;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.ApiStatus;

import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

/** Explicit item IDs excluded from automatic ingredient selection when server protection is enabled. */
public final class IngredientProtection {
    private static final Map<Plugin, Set<String>> OWNERS = new IdentityHashMap<>();
    private static volatile Set<String> ids = Set.of();

    private IngredientProtection() {}

    /** Independent owners may protect the same item. Registrations survive config reloads. */
    public static synchronized boolean register(Plugin owner, String itemId) {
        if (owner == null || !owner.isEnabled()) return false;
        ContentId id = ContentId.parseOrNull(itemId);
        if (id == null || !OWNERS.computeIfAbsent(owner, ignored -> new HashSet<>()).add(id.value())) return false;
        publish();
        return true;
    }

    /** Removes only this owner's declarations, returning the number removed. */
    public static synchronized int unregister(Plugin owner) {
        Set<String> removed = OWNERS.remove(owner);
        if (removed == null) return 0;
        publish();
        return removed.size();
    }

    private static void publish() {
        var merged = new HashSet<String>();
        OWNERS.values().forEach(merged::addAll);
        ids = Set.copyOf(merged);
    }

    /** Immutable read snapshot. */
    public static Set<String> ids() {
        return ids;
    }

    @ApiStatus.Internal
    public static synchronized void clearAll() {
        OWNERS.clear();
        ids = Set.of();
    }
}
