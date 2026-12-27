package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.recipe.RecipeIngredient;
import com.huidu.farmersdelight.util.CommonTagResolver;
import com.huidu.farmersdelight.util.GenerationCache;
import com.huidu.farmersdelight.util.ItemUtils;
import net.momirealms.craftengine.core.util.Key;
import net.momirealms.craftengine.core.util.UniqueKey;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.inventory.ItemStack;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import com.huidu.farmersdelight.config.DebugCategory;

public final class RecipeIngredientIcons {

    // Only return clones of built templates. A full cache still serves uncached values.
    private static final GenerationCache<Key, ItemStack> itemCache = new GenerationCache<>(4096);
    // Resolved tag ingredient option list (build cost tag membership plus CE item creation)
    // is fixed per tag ingredient; cache the result and clear on reload. Callers get clones.
    private static final GenerationCache<RecipeIngredient.Tag, List<ItemStack>> tagOptionsCache = new GenerationCache<>(1024);
    // Choice ingredient display options are likewise fixed. Choice is a record (value equality), safe as a key.
    private static final GenerationCache<RecipeIngredient.Choice, List<ItemStack>> choiceOptionsCache = new GenerationCache<>(2048);
    private static final Collator DISPLAY_NAME_COLLATOR = Collator.getInstance(Locale.SIMPLIFIED_CHINESE);

    private RecipeIngredientIcons() {
    }

    public static void clearCaches() {
        itemCache.invalidate();
        tagOptionsCache.invalidate();
        choiceOptionsCache.invalidate();
    }

    public static void clearItemCache() {
        itemCache.invalidate();
    }

    public static ItemStack createItemFromKey(Key key) {
        return itemCache.get(0, key, RecipeIngredientIcons::buildTemplate).clone();
    }

    private static ItemStack buildTemplate(Key key) {
        try {
            ItemStack customItem = ItemUtils.createItem(key);
            if (customItem != null) {
                return customItem;
            }

            NamespacedKey materialKey = NamespacedKey.fromString(key.toString());
            if (materialKey != null) {
                Material material = Registry.MATERIAL.get(materialKey);
                if (material != null) {
                    return new ItemStack(material);
                }
            }
        } catch (Exception e) {
            FarmersDelightPlugin plugin = FarmersDelightPlugin.getInstance();
            if (plugin != null && plugin.isDebugEnabled(DebugCategory.GUI)) {
                plugin.getLogger().fine(I18n.formatConsole("gui_runtime.create_item_failed", "key", key));
            }
        }
        // On resolution failure (no hit in either CE or the vanilla registry), cache the BARRIER sentinel too, to avoid
        // re-running the CraftEngine + registry lookup every time. All callers treat BARRIER as "unresolved/skip", and it is invalidated when the cache is cleared.
        return new ItemStack(Material.BARRIER);
    }

    public static String buildIngredientDisplayKey(ItemStack item) {
        return ItemUtils.resolveItemId(item);
    }

    public static List<ItemStack> sortIngredientDisplayItems(Collection<ItemStack> items) {
        List<ItemStack> sorted = new ArrayList<>(items);
        if (sorted.size() < 2) return sorted;
        Collator collator = (Collator) DISPLAY_NAME_COLLATOR.clone();
        var names = new java.util.IdentityHashMap<ItemStack, String>();
        for (ItemStack item : sorted) names.put(item, ItemUtils.getDisplayName(item, (String) null));
        sorted.sort((left, right) -> {
            int displayCompare = collator.compare(names.get(left), names.get(right));
            if (displayCompare != 0) {
                return displayCompare;
            }

            String leftId = buildIngredientDisplayKey(left);
            String rightId = buildIngredientDisplayKey(right);
            int keyCompare = leftId.compareTo(rightId);
            if (keyCompare != 0) {
                return keyCompare;
            }

            return left.getType().name().compareTo(right.getType().name());
        });
        return sorted;
    }

    private static List<ItemStack> tagOptions(RecipeIngredient.Tag tag) {
        return tagOptionsCache.get(CommonTagResolver.version(), tag, RecipeIngredientIcons::computeTagIngredientOptions);
    }

    public static List<ItemStack> resolveTagIngredientOptions(RecipeIngredient.Tag tagIngredient) {
        return resolveTagIngredientOptionsPreview(tagIngredient, Integer.MAX_VALUE);
    }

    /** Search only reads templates. GUI slots always get their own copies via the public methods. */
    static boolean matchesTagPreview(RecipeIngredient.Tag tag, int limit, Predicate<ItemStack> readOnlyMatch) {
        return matchesTagPreview(tagOptions(tag), limit, readOnlyMatch);
    }

    static boolean matchesTagPreview(List<ItemStack> options, int limit, Predicate<ItemStack> readOnlyMatch) {
        int count = Math.min(limit, options.size());
        for (int i = 0; i < count; i++) {
            if (readOnlyMatch.test(options.get(i))) return true;
        }
        return false;
    }

    public static List<ItemStack> resolveTagIngredientOptionsPreview(RecipeIngredient.Tag tagIngredient, int limit) {
        List<ItemStack> cached = tagOptions(tagIngredient);
        int count = Math.min(limit, cached.size());
        List<ItemStack> copy = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            copy.add(cached.get(i).clone());
        }
        return copy;
    }

    public static int resolveTagIngredientOptionsSize(RecipeIngredient.Tag tagIngredient) {
        return tagOptions(tagIngredient).size();
    }

    public static List<ItemStack> resolveIngredientOptions(RecipeIngredient ingredient) {
        if (ingredient instanceof RecipeIngredient.Item itemIngredient) {
            ItemStack item = itemIngredient.createStack();
            if (item == null || item.getType().isAir() || item.getType() == Material.BARRIER) {
                return List.of();
            }
            return List.of(item);
        }

        if (ingredient instanceof RecipeIngredient.Tag tagIngredient) {
            return resolveTagIngredientOptions(tagIngredient);
        }

        if (ingredient instanceof RecipeIngredient.Choice choiceIngredient) {
            // Hit the cache (the computed result is not cloned), clone each and return, with semantics identical to resolveTagIngredientOptions,
            // avoiding shared ItemStacks polluting the cache when placed in the GUI and given meta.
            List<ItemStack> cached = choiceOptionsCache.get(CommonTagResolver.version(), choiceIngredient, RecipeIngredientIcons::computeChoiceOptions);
            List<ItemStack> copy = new ArrayList<>(cached.size());
            for (ItemStack item : cached) {
                copy.add(item.clone());
            }
            return copy;
        }

        return List.of();
    }

    private static List<ItemStack> computeTagIngredientOptions(RecipeIngredient.Tag tagIngredient) {
        FarmersDelightPlugin plugin = FarmersDelightPlugin.getInstance();
        Map<String, ItemStack> uniqueDisplays = new LinkedHashMap<>();
        for (UniqueKey uniqueKey : plugin.getCraftEngine().itemManager().itemIdsByTag(tagIngredient.key())) {
            if (tagIngredient.excludedItems().contains(uniqueKey.key())) continue;
            ItemStack item = createItemFromKey(uniqueKey.key());
            if (item == null || item.getType().isAir() || item.getType() == Material.BARRIER) {
                continue;
            }
            uniqueDisplays.putIfAbsent(uniqueKey.toString(), item);
        }
        for (ItemStack item : ItemUtils.createVanillaTagDisplayItems(tagIngredient.key(), Set.of(), Set.of())) {
            uniqueDisplays.putIfAbsent(buildIngredientDisplayKey(item), item);
        }
        // Expand registered tag (c:... and addon) members from the central registry; CE has no native c: tags.
        if (CommonTagResolver.isCommonTag(tagIngredient.key().toString())) {
            for (String memberId : CommonTagResolver.getMembers(tagIngredient.key())) {
                if (uniqueDisplays.containsKey(memberId)) continue;
                // ItemUtils.createItem routes mmoitems:/custom/vanilla ids, unlike createItemFromKey.
                ItemStack item = ItemUtils.createItem(memberId);
                if (item == null || item.getType().isAir() || item.getType() == Material.BARRIER) {
                    continue;
                }
                uniqueDisplays.putIfAbsent(buildIngredientDisplayKey(item), item);
            }
        }
        // A CE member can be excluded by an FD tag and vice versa. Check the merged candidates
        // with the same rule as both stations, without expanding whole exclusion tags per preview.
        filterTagExclusions(uniqueDisplays.values(), tagIngredient, ItemUtils::matchesItemTag);
        return sortIngredientDisplayItems(uniqueDisplays.values());
    }

    @FunctionalInterface
    interface TagMatcher {
        boolean matches(ItemStack item, Key key, Set<Key> excludedItems, Set<Key> excludedTags);
    }

    static void filterTagExclusions(Collection<ItemStack> candidates, RecipeIngredient.Tag tag, TagMatcher matcher) {
        if (tag.excludedItems().isEmpty() && tag.excludedTags().isEmpty()) return;
        candidates.removeIf(item -> !matcher.matches(item, tag.key(), tag.excludedItems(), tag.excludedTags()));
    }

    private static List<ItemStack> computeChoiceOptions(RecipeIngredient.Choice choiceIngredient) {
        Map<String, ItemStack> uniqueDisplays = new LinkedHashMap<>();
        for (RecipeIngredient option : choiceIngredient.options()) {
            for (ItemStack display : resolveIngredientOptions(option)) {
                uniqueDisplays.putIfAbsent(buildIngredientDisplayKey(display), display);
            }
        }
        return sortIngredientDisplayItems(uniqueDisplays.values());
    }
}
