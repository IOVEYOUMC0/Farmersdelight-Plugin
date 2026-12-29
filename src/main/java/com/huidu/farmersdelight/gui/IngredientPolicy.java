package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.api.recipe.IngredientProtection;
import com.huidu.farmersdelight.block.behavior.CookingPotLayout;
import com.huidu.farmersdelight.recipe.RecipeIngredient;
import com.huidu.farmersdelight.util.ItemUtils;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.Collection;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** One player-owned inventory read. Cache identities and protection decisions only for this operation. */
public final class IngredientPolicy {
    private static final int MAX_CHOICES = 64;
    private static final int MAX_KEY_LENGTH = 4096;
    private static final Map<String, Choice> EMPTY = Map.of();
    private static final Map<UUID, Map<String, Choice>> CHOICES = new ConcurrentHashMap<>();
    private static volatile Settings current = Settings.OFF;

    enum Mode { AUTO, VANILLA, POT, PREFER, STRICT }
    record Choice(Mode mode, String id) {
        static final Choice AUTO = new Choice(Mode.AUTO, "");
    }

    private record Settings(boolean repeat, boolean preferences, boolean protect, boolean names, boolean enchanted,
                            Set<String> ids, Set<String> namespaces, Set<NamespacedKey> markers) {
        static final Settings OFF = new Settings(false, false, false, false, false, Set.of(), Set.of(), Set.of());
    }

    public static void reload(ConfigurationSection root) {
        String section = "ingredient-protection.";
        Set<NamespacedKey> markers = new HashSet<>();
        for (String raw : root.getStringList(section + "pdc-keys")) {
            var key = NamespacedKey.fromString(raw);
            if (key != null) markers.add(key);
        }
        Settings next = new Settings(root.getBoolean("recipe-repeat.enabled", true),
                root.getBoolean("ingredient-preference.enabled", false),
                root.getBoolean(section + "enabled", false), root.getBoolean(section + "custom-name", true),
                root.getBoolean(section + "enchanted", true), Set.copyOf(root.getStringList(section + "items")),
                Set.copyOf(root.getStringList(section + "namespaces")), Set.copyOf(markers));
        publish(next);
    }

    private static synchronized void publish(Settings next) {
        current = next;
        if (!next.preferences()) CHOICES.clear();
        if (!next.repeat()) PotRepeat.clear();
    }

    public static void shutdown() {
        publish(Settings.OFF);
        IngredientProtection.clearAll();
    }

    static synchronized void forget(UUID player) {
        CHOICES.remove(player);
        PotRepeat.forget(player);
    }

    static boolean repeatEnabled() {
        return current.repeat();
    }

    static boolean preferencesEnabled() {
        return current.preferences();
    }

    static boolean choose(UUID player, RecipeIngredient ingredient, Choice value) {
        if (!preferencesEnabled() || ingredient instanceof RecipeIngredient.Item || ingredient == null) return false;
        return storeChoice(player, ingredient.stableKey(), value);
    }

    private static synchronized boolean storeChoice(UUID player, String key, Choice value) {
        if (!preferencesEnabled() || key.length() > MAX_KEY_LENGTH) return false;
        Map<String, Choice> old = CHOICES.getOrDefault(player, Map.of());
        if (!old.containsKey(key) && old.size() >= MAX_CHOICES && value.mode() != Mode.AUTO) return false;
        var next = new LinkedHashMap<>(old);
        if (value.mode() == Mode.AUTO) next.remove(key);
        else next.put(key, value);
        if (next.isEmpty()) CHOICES.remove(player);
        else CHOICES.put(player, Map.copyOf(next));
        return true;
    }

    private final UUID player;
    private final Settings settings;
    private final Set<String> protectedIds;
    private final Map<String, Choice> preferences;
    private final Function<ItemStack, String> resolver;
    private Map<ItemStack, String> ids;
    private Map<ItemStack, Boolean> permitted;
    private Map<RecipeIngredient, Choice> choices;

    public static IngredientPolicy forPlayer(Player player) {
        return new IngredientPolicy(player.getUniqueId(), ItemUtils::resolveItemId);
    }

    IngredientPolicy(UUID player, Function<ItemStack, String> resolver) {
        this.player = player;
        this.resolver = resolver;
        settings = current;
        protectedIds = settings.protect() ? IngredientProtection.ids() : Set.of();
        preferences = settings.preferences() ? CHOICES.getOrDefault(player, EMPTY) : EMPTY;
    }

    public boolean isCurrent() {
        return current(player, settings, protectedIds, preferences);
    }

    /** A detached guard for an asynchronous calculation. Do not retain the per-stack memo. */
    public BooleanSupplier validity() {
        UUID viewer = player;
        Settings snapshot = settings;
        Set<String> declarations = protectedIds;
        Map<String, Choice> choices = preferences;
        return () -> current(viewer, snapshot, declarations, choices);
    }

    private static boolean current(UUID player, Settings settings, Set<String> protectedIds, Map<String, Choice> preferences) {
        return settings == current && (!settings.protect() || protectedIds == IngredientProtection.ids())
                && (!settings.preferences() || preferences == CHOICES.getOrDefault(player, EMPTY));
    }

    public boolean protects() {
        return settings.protect();
    }

    private String id(ItemStack stack) {
        if (ids == null) ids = new IdentityHashMap<>();
        return ids.computeIfAbsent(stack, resolver);
    }

    Choice choice(RecipeIngredient ingredient) {
        if (preferences.isEmpty() || ingredient == null || ingredient instanceof RecipeIngredient.Item) return Choice.AUTO;
        if (choices == null) choices = new IdentityHashMap<>();
        return choices.computeIfAbsent(ingredient, i -> preferences.getOrDefault(i.stableKey(), Choice.AUTO));
    }

    boolean hasPreferences() {
        return !preferences.isEmpty();
    }

    BiPredicate<ItemStack, RecipeIngredient> priority(Collection<ItemStack> inputs) {
        if (!hasPreferences()) return null;
        Set<String> existing = new HashSet<>();
        if (preferences.values().stream().anyMatch(c -> c.mode() == Mode.POT)) {
            for (ItemStack input : inputs) {
                if (input != null && !input.isEmpty()) existing.add(id(input));
            }
        }
        return (stack, ingredient) -> rank(stack, ingredient, !existing.isEmpty() && existing.contains(id(stack))) == 0;
    }

    boolean strict(RecipeIngredient ingredient) {
        return choice(ingredient).mode() == Mode.STRICT;
    }

    public boolean allowed(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        if (!settings.protect()) return true;
        if (permitted == null) permitted = new IdentityHashMap<>();
        return permitted.computeIfAbsent(stack, this::checkProtection);
    }

    public boolean canChangePot(CookingPotLayout layout, ItemStack[] pot) {
        if (!settings.protect()) return true;
        if (pot.length != layout.size()) return false;
        for (int slot : layout.inputSlots()) {
            if (pot[slot] != null && !pot[slot].isEmpty() && !allowed(pot[slot])) return false;
        }
        for (int slot : layout.containerSlots()) {
            if (pot[slot] != null && !pot[slot].isEmpty() && !allowed(pot[slot])) return false;
        }
        return true;
    }

    private boolean checkProtection(ItemStack stack) {
        if (!settings.ids().isEmpty() || !settings.namespaces().isEmpty() || !protectedIds.isEmpty()) {
            String id = id(stack);
            if (id == null || settings.ids().contains(id) || protectedIds.contains(id)) return false;
            int separator = id.indexOf(':');
            if (separator > 0 && settings.namespaces().contains(id.substring(0, separator))) return false;
        }
        if ((!settings.names() && !settings.enchanted() && settings.markers().isEmpty()) || !stack.hasItemMeta()) {
            return true;
        }
        var meta = stack.getItemMeta();
        if (meta == null) return false;
        // An item_name component, model or the mere presence of CE data is not a custom_name or a marker.
        if (settings.names() && meta.hasDisplayName() || settings.enchanted() && meta.hasEnchants()) return false;
        for (NamespacedKey marker : settings.markers()) {
            if (meta.getPersistentDataContainer().has(marker)) return false;
        }
        return true;
    }

    /** Additional constraint only. The real recipe matcher must still accept this stack. */
    public boolean accepts(ItemStack stack, RecipeIngredient ingredient) {
        return allowed(stack) && (!strict(ingredient) || choice(ingredient).id().equals(id(stack)));
    }

    public int rank(ItemStack stack, RecipeIngredient ingredient) {
        return rank(stack, ingredient, false);
    }

    public int rank(ItemStack stack, RecipeIngredient ingredient, boolean inPot) {
        Choice selected = choice(ingredient);
        return switch (selected.mode()) {
            case AUTO -> 1;
            case POT -> inPot ? 0 : 1;
            case VANILLA -> id(stack) != null && id(stack).startsWith("minecraft:") ? 0 : 1;
            case PREFER, STRICT -> selected.id().equals(id(stack)) ? 0 : 1;
        };
    }
}
