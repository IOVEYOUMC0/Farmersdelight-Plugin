package com.huidu.farmersdelight.recipe;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.NamespacedKey;

import java.io.Reader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;

final class RecipeUnlockRules {
    static final RecipeUnlockRules EMPTY = new RecipeUnlockRules(Map.of(), Map.of(), Set.of());

    record Matches(Set<String> stations, Set<NamespacedKey> vanilla) {
        static final Matches EMPTY = new Matches(Set.of(), Set.of());
    }

    private record Rule(String station, NamespacedKey vanilla, List<String> required) {}

    private final Map<String, List<Rule>> byItem;
    private final Map<String, List<Rule>> byTag;
    private final Set<String> stationKeys;

    private RecipeUnlockRules(Map<String, List<Rule>> byItem, Map<String, List<Rule>> byTag, Set<String> stationKeys) {
        this.byItem = byItem;
        this.byTag = byTag;
        this.stationKeys = stationKeys;
    }

    static RecipeUnlockRules read(Reader reader) {
        JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
        JsonObject stations = root.getAsJsonObject("stations");
        Map<String, List<Rule>> items = new HashMap<>();
        Map<String, List<Rule>> tags = new HashMap<>();
        root.getAsJsonObject("vanilla").entrySet().forEach(entry -> {
            NamespacedKey id = Objects.requireNonNull(NamespacedKey.fromString(entry.getKey()), entry.getKey());
            index(items, tags, null, id, entry.getValue());
        });
        stations.entrySet().forEach(entry -> index(items, tags, entry.getKey(), null, entry.getValue()));
        return new RecipeUnlockRules(Map.copyOf(items), Map.copyOf(tags), Set.copyOf(stations.keySet()));
    }

    private static void index(Map<String, List<Rule>> items, Map<String, List<Rule>> tags,
                              String station, NamespacedKey vanilla, JsonElement alternatives) {
        for (JsonElement alternative : alternatives.getAsJsonArray()) {
            List<String> required = new ArrayList<>();
            for (JsonElement selector : alternative.getAsJsonArray()) {
                required.add(selector.getAsString());
            }
            if (required.isEmpty()) {
                throw new IllegalArgumentException("Empty recipe unlock criterion");
            }
            Rule rule = new Rule(station, vanilla, List.copyOf(required));
            for (String selector : required) {
                if (selector.startsWith("#")) {
                    tags.computeIfAbsent(selector.substring(1), ignored -> new ArrayList<>()).add(rule);
                } else {
                    items.computeIfAbsent(selector, ignored -> new ArrayList<>()).add(rule);
                }
            }
        }
    }

    boolean hasStationRule(String key) {
        return stationKeys.contains(key);
    }

    Matches match(String itemId, Predicate<String> hasTag, Supplier<Predicate<String>> inventory,
                  boolean includeVanilla) {
        List<Rule> exact = itemId == null ? List.of() : byItem.getOrDefault(itemId, List.of());
        if (exact.isEmpty() && byTag.isEmpty()) {
            return Matches.EMPTY;
        }
        Set<Rule> candidates = new LinkedHashSet<>(exact);
        byTag.forEach((tag, rules) -> {
            if ((includeVanilla || rules.stream().anyMatch(rule -> rule.station() != null)) && hasTag.test(tag)) {
                candidates.addAll(rules);
            }
        });
        if (candidates.isEmpty()) {
            return Matches.EMPTY;
        }
        Set<String> stations = new LinkedHashSet<>();
        Set<NamespacedKey> vanilla = new LinkedHashSet<>();
        Predicate<String> inventoryMatcher = null;
        for (Rule rule : candidates) {
            if (rule.vanilla() != null && !includeVanilla) {
                continue;
            }
            if (rule.required().size() > 1) {
                if (inventoryMatcher == null) {
                    inventoryMatcher = inventory.get();
                }
                if (!rule.required().stream().allMatch(inventoryMatcher)) {
                    continue;
                }
            }
            if (rule.station() == null) {
                vanilla.add(rule.vanilla());
            } else {
                stations.add(rule.station());
            }
        }
        return new Matches(stations, vanilla);
    }
}
