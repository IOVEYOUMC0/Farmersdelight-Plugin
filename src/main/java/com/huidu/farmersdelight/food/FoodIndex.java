package com.huidu.farmersdelight.food;

import com.huidu.farmersdelight.api.FarmersDelightApi;
import com.huidu.farmersdelight.api.buff.CustomBuffRegistry;
import com.huidu.farmersdelight.api.food.FoodEffectInfo;
import com.huidu.farmersdelight.api.food.FoodProfile;
import com.huidu.farmersdelight.api.food.FoodRegistry;
import com.huidu.farmersdelight.api.food.FoodRegistry.Effect;
import com.huidu.farmersdelight.api.food.FoodRegistry.Kind;
import com.huidu.farmersdelight.api.food.FoodRegistry.Snapshot;
import com.huidu.farmersdelight.api.recipe.JumpTarget;
import com.huidu.farmersdelight.api.recipe.ViewableRecipe;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.listener.FoodEatListener;
import com.huidu.farmersdelight.util.ItemUtils;
import com.huidu.farmersdelight.util.scheduler.SchedulerAdapter;
import io.papermc.paper.datacomponent.DataComponentTypes;
import net.momirealms.craftengine.bukkit.api.CraftEngineItems;
import net.momirealms.craftengine.core.item.processor.ComponentsProcessor;
import net.momirealms.craftengine.core.item.processor.FoodProcessor;
import org.bukkit.Registry;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;

/** Global scheduler builds in slices. Only immutable metadata crosses a scheduler boundary. */
record FoodIndex(Snapshot data, Map<String, String> search, List<String> listed, List<String> namespaces,
                 List<String> categories, Map<String, String> buffNames, Map<String, String> glyphs,
                 FoodRegistry.Declarations contributions, Map<String, List<JumpTarget>> addonUses, FoodOptions.Icons icons,
                 Map<String, List<FoodEffectInfo>> consumptions) {
    static final class Build {
        private final FoodRegistry.Declarations declarations = FoodRegistry.declarations();
        private final FoodOptions options;
        private final FoodEatListener listener;
        private final ArrayDeque<String> ids;
        private final Map<String, FoodProfile> foods = new LinkedHashMap<>();
        private final Map<String, String> names = new LinkedHashMap<>();
        private final Map<String, String> buffs = new LinkedHashMap<>();
        private final Map<String, String> glyphs = new LinkedHashMap<>();
        private final Map<String, Effect> effects = new LinkedHashMap<>();
        private final Map<String, Set<JumpTarget>> uses = new LinkedHashMap<>();
        private record Input(String type, ViewableRecipe view) {}
        private final ArrayDeque<Input> inputs = new ArrayDeque<>();

        private final CompletableFuture<Map<String, List<FoodEffectInfo>>> metadata;
        private Map<String, List<FoodEffectInfo>> consumptions;

        Build(FoodOptions options, FoodEatListener listener, FoodConsumptions.Cache cache, SchedulerAdapter scheduler) {
            this.options = options;
            this.listener = listener;
            var queue = new TreeSet<String>();
            for (var type : Registry.ITEM) {
                if (type.hasDefaultData(DataComponentTypes.FOOD)) queue.add(type.getKey().toString());
            }
            var sources = new LinkedHashMap<String, FoodConsumptions.Source>();
            if (ItemUtils.isAnyCustomItemLoaded()) {
                var parser = FoodConsumptions.itemParser();
                CraftEngineItems.loadedItems().forEach((key, definition) -> {
                    for (var processor : definition.processors()) {
                        if (processor instanceof FoodProcessor || processor instanceof ComponentsProcessor) {
                            queue.add(key.toString());
                            break;
                        }
                    }
                    if (queue.contains(definition.material().toString())) queue.add(key.toString());
                    if (queue.contains(key.toString())) FoodConsumptions.collect(sources, parser, key, definition);
                });
            }
            metadata = cache.load(sources, scheduler);
            queue.addAll(declarations.foods().keySet());
            queue.addAll(options.overrides().keySet());
            ids = new ArrayDeque<>(queue);
            for (var potion : Registry.MOB_EFFECT) {
                String id = potion.getKey().toString();
                effects.put(id, new Effect(id, Kind.valueOf(potion.getEffectCategory().name()), null, null, null));
            }
            if (CustomBuffRegistry.isSystemEnabled()) for (var buff : CustomBuffRegistry.all()) {
                try {
                    var display = buff.display();
                    Kind kind = buff.isHarmful() ? Kind.HARMFUL : Kind.valueOf(display.category().toUpperCase(Locale.ROOT));
                    effects.put(buff.id(), new Effect(buff.id(), kind, null, null, null));
                    if (buff.nameKey() != null && !buff.nameKey().isBlank()) buffs.put(buff.id(), buff.nameKey());
                    if (!display.icon().isBlank()) glyphs.put(buff.id(), display.icon());
                } catch (RuntimeException | LinkageError invalid) {
                    I18n.logWarning("food.invalid", "path", "CustomBuff");
                }
            }
            effects.putAll(declarations.effects());
            for (var type : FarmersDelightApi.get().recipeTypes()) {
                try {
                    String name = type.id();
                    if (name != null) for (var recipe : type.recipes()) {
                        if (recipe != null) inputs.add(new Input(name, recipe));
                    }
                } catch (RuntimeException | LinkageError invalid) {
                    I18n.logWarning("food.invalid", "path", "RecipeType");
                }
            }
        }

        long revision() { return declarations.generation(); }

        boolean advance() {
            int budget = options.batch();
            while (budget > 0 && !inputs.isEmpty()) {
                budget--;
                var input = inputs.removeFirst();
                try {
                    String recipeId = input.view().id();
                    if (recipeId == null) continue;
                    var target = new JumpTarget(input.type(), recipeId);
                    for (var item : input.view().inputs()) {
                        String id = ItemUtils.resolveItemId(item);
                        if (id != null) uses.computeIfAbsent(id, ignored -> new LinkedHashSet<>()).add(target);
                    }
                } catch (RuntimeException | LinkageError invalid) {
                    I18n.logWarning("food.invalid", "path", input.type());
                }
            }
            if (consumptions == null) consumptions = metadata.getNow(null);
            if (consumptions == null) return false;
            for (int i = 0; i < budget && !ids.isEmpty(); i++) {
                String id = ids.removeFirst();
                try {
                    ItemStack item = FoodProfiles.stack(id);
                    if (item == null && !declarations.foods().containsKey(id)) continue;
                    FoodProfile profile = describe(id, item, listener, declarations, options, consumptions.get(id));
                    if (profile == null) continue;
                    foods.put(id, profile);
                    String search = id + " " + (profile.displayName() == null ? "" : profile.displayName());
                    if (item != null) search += " " + ItemUtils.getDisplayName(item, "zh_cn") + " "
                            + ItemUtils.getDisplayName(item, "en_us");
                    names.put(id, search.toLowerCase(Locale.ROOT));
                } catch (RuntimeException | LinkageError invalid) {
                    I18n.logWarning("food.invalid", "path", id + " (" + invalid.getClass().getSimpleName() + ")");
                }
            }
            return ids.isEmpty() && inputs.isEmpty();
        }

        FoodIndex finish() {
            var categories = new LinkedHashMap<String, FoodRegistry.Category>();
            for (String key : FoodProfiles.CATEGORIES) {
                String id = "farmersdelight:" + key;
                categories.put(id, new FoodRegistry.Category(id, id));
            }
            categories.putAll(declarations.categories());
            categories.putAll(options.categories());
            return index(foods, categories, effects, names, buffs, glyphs, declarations, freezeLists(uses),
                    options.icons(), consumptions);
        }
    }

    static FoodProfile describe(String id, ItemStack stack, FoodEatListener listener,
                                FoodRegistry.Declarations declarations, FoodOptions options, List<FoodEffectInfo> deployed) {
        FoodProfile addon = declarations.foods().get(id);
        var override = options.overrides().get(id);
        FoodProfile base = stack == null ? null : FoodProfiles.detect(id, stack, listener,
                addon != null || override != null, deployed);
        FoodProfile contributed = FoodProfiles.merge(base, addon, declarations.owners().get(id), false);
        return override == null ? contributed : FoodProfiles.merge(contributed, override.profile(), null, override.replaceEffects());
    }

    static FoodIndex index(Map<String, FoodProfile> foods, Map<String, FoodRegistry.Category> categories,
                           Map<String, Effect> declarations, Map<String, String> names,
                           Map<String, String> buffs, Map<String, String> glyphs, FoodRegistry.Declarations contributions,
                           Map<String, List<JumpTarget>> addonUses, FoodOptions.Icons icons,
                           Map<String, List<FoodEffectInfo>> consumptions) {
        var effects = new LinkedHashMap<>(declarations);
        var allCategories = new LinkedHashMap<>(categories);
        var byEffect = new LinkedHashMap<String, Set<String>>();
        var byStation = new LinkedHashMap<String, Set<String>>();
        var listed = new ArrayList<String>();
        var namespaces = new TreeSet<String>();
        var used = new TreeSet<String>();
        for (FoodProfile food : foods.values()) {
            allCategories.putIfAbsent(food.category(), new FoodRegistry.Category(food.category(), food.category()));
            if (Boolean.TRUE.equals(food.listed())) {
                listed.add(food.id());
                namespaces.add(food.namespace());
                used.add(food.category());
            }
            for (var effect : food.effects()) {
                effects.computeIfAbsent(effect.id(), id -> new Effect(id,
                        effect.conditional() ? Kind.CONDITIONAL : Kind.NEUTRAL, null, null, null));
                byEffect.computeIfAbsent(effect.id(), key -> new LinkedHashSet<>()).add(food.id());
            }
            for (var recipe : food.recipes()) {
                byStation.computeIfAbsent(recipe.typeId(), key -> new LinkedHashSet<>()).add(food.id());
            }
        }
        return new FoodIndex(new Snapshot(freeze(foods), freeze(allCategories), freeze(effects),
                freezeLists(byEffect), freezeLists(byStation)), Map.copyOf(names),
                List.copyOf(listed), List.copyOf(namespaces), List.copyOf(used), Map.copyOf(buffs), Map.copyOf(glyphs),
                contributions, addonUses, icons, consumptions);
    }

    private static <T> Map<String, T> freeze(Map<String, T> source) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }

    private static <T> Map<String, List<T>> freezeLists(Map<String, Set<T>> source) {
        var result = new LinkedHashMap<String, List<T>>();
        source.forEach((key, value) -> result.put(key, List.copyOf(value)));
        return Collections.unmodifiableMap(result);
    }
}
