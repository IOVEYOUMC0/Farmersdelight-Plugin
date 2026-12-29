package com.huidu.farmersdelight.api.food;

import com.huidu.farmersdelight.api.content.ContentId;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.ApiStatus;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Addons contribute descriptions only. No addon callback or mutable stack is retained in a snapshot. */
public final class FoodRegistry {
    public record Category(String id, String name) {
        public Category {
            id = ContentId.parse(id).value();
            Objects.requireNonNull(name);
        }
    }

    public enum Kind { BENEFICIAL, HARMFUL, NEUTRAL, CONDITIONAL }

    /** Text fields are literals. A null name allows a registered buff or potion translation. */
    public record Effect(String id, Kind kind, String name, String description, String iconItemId) {
        public Effect {
            id = ContentId.parse(id).value();
            Objects.requireNonNull(kind);
            if (iconItemId != null) iconItemId = ContentId.parse(iconItemId).value();
        }
    }

    private record Entry<T>(Plugin owner, T value) {}
    private static final Map<String, Entry<FoodProfile>> FOODS = new LinkedHashMap<>();
    private static final Map<String, Entry<Category>> CATEGORIES = new LinkedHashMap<>();
    private static final Map<String, Entry<Effect>> EFFECTS = new LinkedHashMap<>();
    private static volatile Runnable update;
    private static volatile Snapshot snapshot = Snapshot.EMPTY;
    private static Map<String, FoodProfile> trackingOverrides = Map.of();
    private static long revision;

    private FoodRegistry() {}

    public static boolean register(Plugin owner, FoodProfile food) {
        return register(owner, food.id(), food, FOODS);
    }

    public static boolean registerCategory(Plugin owner, Category category) {
        return register(owner, category.id(), category, CATEGORIES);
    }

    public static boolean registerEffect(Plugin owner, Effect effect) {
        return register(owner, effect.id(), effect, EFFECTS);
    }

    private static <T> boolean register(Plugin owner, String id, T value, Map<String, Entry<T>> entries) {
        synchronized (FoodRegistry.class) {
            Entry<T> old = entries.get(id);
            if (!owner.isEnabled() || old != null && old.owner != owner) return false;
            entries.put(id, new Entry<>(owner, value));
            invalidate();
        }
        notifyChange();
        return true;
    }

    public static void unregister(Plugin owner) {
        synchronized (FoodRegistry.class) {
            boolean changed = FOODS.values().removeIf(entry -> entry.owner == owner);
            changed |= CATEGORIES.values().removeIf(entry -> entry.owner == owner);
            changed |= EFFECTS.values().removeIf(entry -> entry.owner == owner);
            if (!changed) return;
            invalidate();
        }
        notifyChange();
    }

    private static void invalidate() {
        revision++;
        snapshot = Snapshot.EMPTY;
    }

    public static Optional<FoodProfile> find(String id) {
        return id == null ? Optional.empty() : Optional.ofNullable(snapshot.foods.get(id));
    }

    public static Map<String, FoodProfile> foods() { return snapshot.foods; }
    public static Map<String, Category> categories() { return snapshot.categories; }
    public static Map<String, Effect> effects() { return snapshot.effects; }
    public static List<String> byEffect(String id) { return snapshot.byEffect.getOrDefault(id, List.of()); }
    public static List<String> byStation(String id) { return snapshot.byStation.getOrDefault(id, List.of()); }
    public static boolean ready() { return snapshot != Snapshot.EMPTY; }

    /** A null answer leaves recognition to the consumed stack. Declarations remain authoritative
     * while an index is being built, including the first build and owner replacement. */
    @ApiStatus.Internal
    public static Boolean tracked(String id) {
        if (id == null) return null;
        var published = snapshot;
        var food = published.foods.get(id);
        if (food != null) return food.tracked();
        synchronized (FoodRegistry.class) {
            var override = trackingOverrides.get(id);
            if (override != null && override.tracked() != null) return override.tracked();
            // A dynamic CE definition can be intentionally omitted from the display index.
            // Keep explicit denials in force without treating an absent item as a new food.
            if (published != Snapshot.EMPTY) return null;
            var registration = FOODS.get(id);
            if (registration != null) return !Boolean.FALSE.equals(registration.value.tracked());
            return override == null ? null : Boolean.TRUE;
        }
    }

    @ApiStatus.Internal
    public record Snapshot(Map<String, FoodProfile> foods, Map<String, Category> categories, Map<String, Effect> effects,
                           Map<String, List<String>> byEffect, Map<String, List<String>> byStation) {
        static final Snapshot EMPTY = new Snapshot(Map.of(), Map.of(), Map.of(), Map.of(), Map.of());
    }

    @ApiStatus.Internal
    public record Declarations(long generation, Map<String, FoodProfile> foods, Map<String, String> owners,
                               Map<String, Category> categories, Map<String, Effect> effects) {}

    @ApiStatus.Internal
    public static synchronized Declarations declarations() {
        var owners = new LinkedHashMap<String, String>();
        FOODS.forEach((id, entry) -> owners.put(id, entry.owner.getName()));
        return new Declarations(revision, copy(FOODS), Map.copyOf(owners), copy(CATEGORIES), copy(EFFECTS));
    }

    private static <T> Map<String, T> copy(Map<String, Entry<T>> entries) {
        var values = new LinkedHashMap<String, T>();
        entries.forEach((id, entry) -> values.put(id, entry.value));
        return Collections.unmodifiableMap(values);
    }

    @ApiStatus.Internal
    public static synchronized boolean publish(long generation, Snapshot result) {
        if (generation != revision || update == null) return false;
        snapshot = result;
        return true;
    }

    @ApiStatus.Internal
    public static void refresh() {
        synchronized (FoodRegistry.class) { invalidate(); }
        notifyChange();
    }

    // Never invoke the service while holding the registry lock. Registration already invalidated it.
    private static void notifyChange() {
        Runnable action = update;
        if (action != null) action.run();
    }

    @ApiStatus.Internal
    public static synchronized void bind(Runnable action) {
        bind(action, Map.of());
    }

    @ApiStatus.Internal
    public static synchronized void bind(Runnable action, Map<String, FoodProfile> overrides) {
        trackingOverrides = action == null ? Map.of() : Map.copyOf(overrides);
        update = action;
        invalidate();
    }

    @ApiStatus.Internal
    public static synchronized void clear() {
        bind(null);
        FOODS.clear();
        CATEGORIES.clear();
        EFFECTS.clear();
    }
}
