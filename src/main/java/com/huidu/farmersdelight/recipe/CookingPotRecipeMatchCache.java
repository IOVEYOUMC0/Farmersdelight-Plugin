package com.huidu.farmersdelight.recipe;

import java.util.LinkedHashMap;
import java.util.Map;

/** Both tables share the publication monitor. Only positive hits refresh eviction order. */
final class CookingPotRecipeMatchCache {

    static final int MAX_CACHE_SIZE = 2048;

    private final Map<String, Lookup> hits = boundedTable(true);
    private final Map<String, Lookup> misses = boundedTable(false);

    private static Map<String, Lookup> boundedTable(boolean accessOrder) {
        return new LinkedHashMap<>(MAX_CACHE_SIZE + 1, 0.75f, accessOrder) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Lookup> eldest) {
                return size() > MAX_CACHE_SIZE;
            }
        };
    }

    /** Returns a hit, a remembered miss, or an empty lookup. */
    synchronized Lookup lookup(String key) {
        if (key == null) {
            return Lookup.EMPTY;
        }
        Lookup cached = hits.get(key);
        return cached != null ? cached : misses.getOrDefault(key, Lookup.EMPTY);
    }

    /** Stores a positive result or remembers a negative result. */
    synchronized void store(String key, CookingPotRecipe result) {
        if (key == null) {
            return;
        }
        if (result == null) {
            hits.remove(key);
            misses.put(key, Lookup.MISS);
        } else {
            misses.remove(key);
            hits.put(key, new Lookup(result, false));
        }
    }

    synchronized void clear() {
        hits.clear();
        misses.clear();
    }

    record Lookup(CookingPotRecipe recipe, boolean miss) {
        private static final Lookup EMPTY = new Lookup(null, false);
        private static final Lookup MISS = new Lookup(null, true);
    }
}
