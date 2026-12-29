package com.huidu.farmersdelight.food;

import com.huidu.farmersdelight.api.FarmersDelightApi;
import com.huidu.farmersdelight.api.buff.CustomBuffRegistry;
import com.huidu.farmersdelight.api.content.ContentId;
import com.huidu.farmersdelight.api.food.FoodEffectInfo;
import com.huidu.farmersdelight.api.food.FoodProfile;
import com.huidu.farmersdelight.api.item.FarmersDelightItems;
import com.huidu.farmersdelight.effect.FoodBuffFunction;
import com.huidu.farmersdelight.listener.FoodEatListener;
import com.huidu.farmersdelight.util.ItemUtils;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.consumable.ConsumeEffect;
import net.momirealms.craftengine.bukkit.api.CraftEngineItems;
import net.momirealms.craftengine.core.item.ItemDefinition;
import net.momirealms.craftengine.core.item.processor.ConditionalProcessor;
import net.momirealms.craftengine.core.item.processor.FoodProcessor;
import net.momirealms.craftengine.core.item.processor.FunctionProcessor;
import net.momirealms.craftengine.core.plugin.context.EventTrigger;
import net.momirealms.craftengine.core.util.Key;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

final class FoodProfiles {
    static final String DYNAMIC = "farmersdelight:conditional";
    static final String REMOVE = "farmersdelight:remove/";
    static final String CLEAR = "farmersdelight:clear_effects";
    static final String TELEPORT = "farmersdelight:teleport_randomly";
    static final List<String> CATEGORIES = List.of("staple", "meat", "vegetable", "fruit", "soup",
            "drink", "dessert", "snack", "feast", "other");

    private FoodProfiles() {}

    static boolean safeToBuild(ItemDefinition definition) {
        if (definition != null) {
            for (var processor : definition.processors()) {
                if (processor instanceof FunctionProcessor || processor instanceof ConditionalProcessor) return false;
            }
        }
        return true;
    }

    static ItemStack stack(String id) {
        if (ContentId.parseOrNull(id) == null || !safeToBuild(CraftEngineItems.byId(Key.of(id)))) return null;
        return FarmersDelightItems.create(id);
    }

    // External providers can return case-sensitive or multi-part ids. Keep those exact ids for
    // ordinary ingredient queries, but never pass them to CE or a namespaced FoodProfile.
    static boolean supportsProfile(String id) {
        return id != null && id.length() <= 256 && ContentId.parseOrNull(id) != null;
    }

    static FoodProfile detect(String id, ItemStack item, FoodEatListener listener, boolean declared,
                              List<FoodEffectInfo> deployed) {
        if (!supportsProfile(id)) return null;
        var properties = item.getData(DataComponentTypes.FOOD);
        var use = item.getData(DataComponentTypes.CONSUMABLE);
        var definition = CraftEngineItems.byId(Key.of(id));
        FoodProcessor fallback = null;
        if (properties == null && definition != null) {
            for (var processor : definition.processors()) {
                if (processor instanceof FoodProcessor food) fallback = food;
            }
        }
        if (!recognizes(declared, use != null, properties != null, fallback != null)) return null;

        Integer nutrition = null;
        Double saturation = null;
        Boolean alwaysEdible = null;
        if (properties != null) {
            nutrition = properties.nutrition();
            saturation = points(properties.saturation());
            alwaysEdible = properties.canAlwaysEat();
        } else if (fallback != null) {
            nutrition = fallback.nutrition();
            saturation = points(fallback.saturation());
            alwaysEdible = fallback.canAlwaysEat();
        }
        var effects = new ArrayList<FoodEffectInfo>();
        if (use != null) {
            for (var effect : use.consumeEffects()) {
                if (effect instanceof ConsumeEffect.ApplyStatusEffects apply) {
                    for (var potion : apply.effects()) {
                        effects.add(potion(potion.getType().getKey().toString(), potion.getAmplifier(),
                                potion.getDuration(), apply.probability()));
                    }
                } else if (effect instanceof ConsumeEffect.RemoveStatusEffects remove) {
                    for (var key : remove.removeEffects()) effects.add(removal(key));
                } else if (effect instanceof ConsumeEffect.ClearAllStatusEffects) {
                    effects.add(new FoodEffectInfo(CLEAR, null, null, 1d, false));
                } else if (effect instanceof ConsumeEffect.TeleportRandomly) {
                    effects.add(new FoodEffectInfo(TELEPORT, null, null, null, false));
                } else if (!(effect instanceof ConsumeEffect.PlaySound)) {
                    conditional(effects);
                }
            }
        }
        if (definition != null) {
            var functions = definition.eventFunctions(EventTrigger.CONSUME);
            if (functions != null && !functions.isEmpty() && deployed != null) {
                for (var effect : deployed) {
                    if (CustomBuffRegistry.isSystemEnabled() || !effect.id().equals("farmersdelight:comfort")
                            && !effect.id().equals("farmersdelight:nourishment")) effects.add(effect);
                }
            } else if (functions != null) for (var function : functions) {
                if (function instanceof FoodBuffFunction<?> buff) {
                    if (CustomBuffRegistry.isSystemEnabled()) effects.add(buff.description());
                } else conditional(effects);
            }
        }
        if (listener != null && CustomBuffRegistry.isSystemEnabled()) {
            for (var effect : listener.descriptions(id)) if (!effects.contains(effect)) effects.add(effect);
        }
        Set<String> tags = ItemUtils.getItemTagIds(item);
        var remainder = item.getData(DataComponentTypes.USE_REMAINDER);
        ContentId remainderId = remainder == null ? null : FarmersDelightItems.contentIdOf(remainder.transformInto());
        return new FoodProfile(id, null, null, id, classify(id, tags), nutrition, saturation,
                use == null ? null : points(use.consumeSeconds()), alwaysEdible,
                remainderId == null ? null : remainderId.value(),
                effects, null, tags, FarmersDelightApi.get().findRecipesProducing(item), true, true);
    }

    static boolean recognizes(boolean declared, boolean consumable, boolean food, boolean ceFood) {
        return declared || consumable && (food || ceFood);
    }

    private static void conditional(List<FoodEffectInfo> effects) {
        var unknown = new FoodEffectInfo(DYNAMIC, null, null, null, true);
        if (!effects.contains(unknown)) effects.add(unknown);
    }

    static FoodEffectInfo potion(String id, int amplifier, int duration, float probability) {
        return new FoodEffectInfo(id, Math.addExact(amplifier, 1), duration, points(probability), false);
    }

    static FoodEffectInfo removal(io.papermc.paper.registry.TypedKey<org.bukkit.potion.PotionEffectType> effect) {
        // Paper 26.4.1 no longer exposes Adventure Key methods directly on TypedKey.
        return removal(effect.key().asString());
    }

    // A food that cures poison must never be indexed as granting poison.
    static FoodEffectInfo removal(String id) {
        return new FoodEffectInfo(REMOVE + id.replace(':', '/'), null, null, 1d, false);
    }

    // Component saturation already includes the nutrition and the factor of two.
    static Double points(float value) {
        return Float.isFinite(value) && value >= 0 ? Double.valueOf(Float.toString(value)) : null;
    }

    static String classify(String id, Set<String> tags) {
        String category;
        if (tags.contains("farmersdelight:feasts")) category = "feast";
        else if (tags.contains("farmersdelight:drinks") || tags.contains("c:drinks")) category = "drink";
        // Existing onion soup packs only tag this dish as a meal. Classification must not broaden recipe tags.
        else if (tags.contains("c:foods/soup") || tags.contains("c:foods/soups")
                || "farmersdelight:onion_soup".equals(id)) category = "soup";
        else if (tags.contains("farmersdelight:sweets") || tags.contains("farmersdelight:pies")
                || tags.contains("c:foods/pie") || tags.contains("c:foods/cookie")) category = "dessert";
        else if (tags.contains("c:foods/fruit") || tags.contains("c:foods/fruits")) category = "fruit";
        else if (tags.contains("c:foods/vegetable") || tags.contains("c:foods/vegetables")) category = "vegetable";
        else if (tags.contains("c:foods/cooked_meat") || tags.contains("c:foods/raw_meat")) category = "meat";
        else if (tags.contains("farmersdelight:snacks")) category = "snack";
        else if (tags.contains("farmersdelight:meals") || tags.contains("c:foods/bread")) category = "staple";
        else category = switch (id) {
            case "minecraft:apple", "minecraft:golden_apple", "minecraft:enchanted_golden_apple",
                    "minecraft:melon_slice", "minecraft:chorus_fruit", "minecraft:sweet_berries",
                    "minecraft:glow_berries" -> "fruit";
            case "minecraft:beetroot_soup", "minecraft:mushroom_stew", "minecraft:rabbit_stew",
                    "minecraft:suspicious_stew" -> "soup";
            case "minecraft:carrot", "minecraft:beetroot", "minecraft:potato", "minecraft:baked_potato",
                    "minecraft:golden_carrot" -> "vegetable";
            case "minecraft:bread" -> "staple";
            case "minecraft:honey_bottle" -> "drink";
            case "minecraft:pumpkin_pie", "minecraft:cookie" -> "dessert";
            default -> "other";
        };
        return "farmersdelight:" + category;
    }

    static FoodProfile merge(FoodProfile base, FoodProfile extra, String owner, boolean replaceEffects) {
        if (extra == null) return base;
        if (base == null) base = new FoodProfile(extra.id(), owner, null, extra.id(),
                classify(extra.id(), extra.tags()), null, null, null, null, null, List.of(), null,
                Set.of(), List.of(), true, true);
        if (!base.id().equals(extra.id())) throw new IllegalArgumentException("Food id mismatch");
        var effects = new ArrayList<FoodEffectInfo>();
        if (!replaceEffects) {
            var replaced = new LinkedHashSet<String>();
            for (var effect : extra.effects()) replaced.add(effect.id());
            for (var effect : base.effects()) if (!replaced.contains(effect.id())) effects.add(effect);
        }
        effects.addAll(extra.effects());
        var tags = new LinkedHashSet<>(base.tags());
        tags.addAll(extra.tags());
        var recipes = new LinkedHashSet<>(base.recipes());
        recipes.addAll(extra.recipes());
        return new FoodProfile(base.id(), pick(extra.addon(), pick(owner, base.addon())),
                pick(extra.displayName(), base.displayName()), pick(extra.displayItemId(), base.displayItemId()),
                pick(extra.category(), base.category()), pick(extra.nutrition(), base.nutrition()),
                pick(extra.saturation(), base.saturation()), pick(extra.seconds(), base.seconds()),
                pick(extra.alwaysEdible(), base.alwaysEdible()), pick(extra.remainder(), base.remainder()),
                effects, pick(extra.description(), base.description()), tags, List.copyOf(recipes),
                pick(extra.listed(), base.listed()), pick(extra.tracked(), base.tracked()));
    }

    private static <T> T pick(T value, T fallback) { return value != null ? value : fallback; }
}
