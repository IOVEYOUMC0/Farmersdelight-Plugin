package com.huidu.farmersdelight.food;

import com.huidu.farmersdelight.api.food.FoodEffectInfo;
import com.huidu.farmersdelight.api.food.FoodProfile;
import com.huidu.farmersdelight.api.food.FoodRegistry;
import com.huidu.farmersdelight.api.item.FarmersDelightItems;
import com.huidu.farmersdelight.api.text.FarmersDelightText;
import com.huidu.farmersdelight.gui.recipebook.RecipeBookGui;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.manager.BuffPackNames;
import com.huidu.farmersdelight.statistics.TasteHistory;
import com.huidu.farmersdelight.util.ItemUtils;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static com.huidu.farmersdelight.food.FoodMenu.field;
import static com.huidu.farmersdelight.food.FoodMenu.text;

final class FoodLore {
    private FoodLore() {}

    static ItemStack icon(FoodIndex index, Player viewer, String id, FoodProfile food) {
        return icon(index, viewer, id, food, FoodProfiles.stack(id));
    }

    static ItemStack icon(FoodIndex index, Player viewer, String id, FoodProfile food, ItemStack source) {
        Material fallback = food == null ? Material.PAPER : fallback(food.category(), source == null ? null : source.getType());
        ItemStack icon = preview(index, viewer, source, fallback);
        if (source == null && id != null) RecipeBookGui.rename(icon, Component.text(id));
        icon.setAmount(1);
        return icon;
    }

    // Unknown categories can span a whole addon. Preserve the model's vanilla base as a visual cue.
    static Material fallback(String category, Material base) {
        return switch (category) {
            case "farmersdelight:staple" -> Material.BREAD;
            case "farmersdelight:meat" -> Material.COOKED_BEEF;
            case "farmersdelight:vegetable" -> Material.CARROT;
            case "farmersdelight:soup" -> Material.MUSHROOM_STEW;
            case "farmersdelight:drink" -> Material.HONEY_BOTTLE;
            case "farmersdelight:dessert" -> Material.PUMPKIN_PIE;
            case "farmersdelight:snack" -> Material.COOKIE;
            case "farmersdelight:feast" -> Material.CAKE;
            case "farmersdelight:fruit" -> Material.APPLE;
            default -> base == null ? Material.PAPER : base;
        };
    }

    /** Copy only visible text to a vanilla carrier. A CE stack may reapply its model on packet send. */
    static ItemStack preview(FoodIndex index, Player viewer, ItemStack item, Material fallback) {
        if (item == null || item.isEmpty()) return new ItemStack(fallback);
        if (index.icons().usePack(viewer.hasResourcePack())) return item.clone();
        return vanillaPreview(viewer, item, fallback);
    }

    static ItemStack vanillaPreview(Player viewer, ItemStack item, Material fallback) {
        var original = item.getItemMeta();
        var model = original == null ? null : original.getItemModel();
        if (!ItemUtils.isCustomItem(item) && (model == null || model.getNamespace().equals("minecraft"))
                && (original == null || !original.hasCustomModelDataComponent())) return item.clone();
        int amount = Math.clamp(item.getAmount(), 1, 99);
        var vanilla = new ItemStack(fallback);
        if (amount > vanilla.getMaxStackSize()) vanilla.editMeta(meta -> meta.setMaxStackSize(amount));
        vanilla.setAmount(amount);
        String locale = I18n.getPlayerLocale(viewer);
        RecipeBookGui.rename(vanilla, localize(FarmersDelightItems.displayNameOf(item, viewer), locale));
        if (original != null && original.hasLore()) {
            RecipeBookGui.applyLore(vanilla, original.lore().stream().map(line -> localize(line, locale)).toList());
        }
        return vanilla;
    }

    static Component localize(Component component, String locale) {
        if (component instanceof TranslatableComponent translated && !translated.key().contains(".minecraft.")) {
            String key = translated.key();
            String value = I18n.get(key, locale);
            if (value.isBlank() || value.equals(key)) value = BuffPackNames.bundled(key, locale);
            if (!value.isBlank()) component = translated.fallback(value);
        }
        if (component.children().isEmpty()) return component;
        return component.children(component.children().stream().map(child -> localize(child, locale)).toList());
    }

    static Component category(FoodIndex index, Player player, String id) {
        var category = index.data().categories().get(id);
        if (category != null && !category.name().equals(id)) return Component.text(category.name());
        String path = id.substring(id.indexOf(':') + 1);
        return id.startsWith("farmersdelight:") && FoodProfiles.CATEGORIES.contains(path)
                ? text(player, "category_" + path) : Component.text(id);
    }

    static List<Component> lines(FoodIndex index, Player player, FoodProfile food, TasteHistory.Snapshot history) {
        var lines = new ArrayList<Component>();
        lines.add(field(player, "source", food.addon() == null ? food.namespace() : food.addon()));
        lines.add(field(player, "category", category(index, player, food.category())));
        if (food.nutrition() != null) lines.add(field(player, "nutrition", food.nutrition()));
        if (food.saturation() != null) lines.add(field(player, "saturation", decimal(food.saturation())));
        if (food.seconds() != null) lines.add(field(player, "seconds", decimal(food.seconds())));
        if (food.alwaysEdible() != null) lines.add(text(player, food.alwaysEdible() ? "always" : "hungry"));
        if (food.remainder() != null) lines.add(field(player, "remainder", food.remainder()));
        for (var effect : food.effects()) lines.add(format(index, player, effect));
        if (food.description() != null) lines.add(Component.text(food.description()));
        if (Boolean.TRUE.equals(food.tracked())) {
            switch (history.state()) {
                case READY -> {
                    long count = history.count(food.id());
                    lines.add(text(player, count > 0 ? "eaten" : "uneaten"));
                    lines.add(field(player, "count", count));
                }
                case NOT_LOADED, LOADING -> lines.add(text(player, "loading"));
                case UNAVAILABLE -> lines.add(text(player, "unavailable"));
                default -> { }
            }
        }
        return lines;
    }

    static String decimal(double amount) {
        return BigDecimal.valueOf(amount).stripTrailingZeros().toPlainString();
    }

    private static Component format(FoodIndex index, Player player, FoodEffectInfo effect) {
        Component line = effectName(index, player, effect.id());
        if (effect.level() != null) line = line.appendSpace().append(field(player, "level", effect.level()));
        Integer ticks = effect.durationTicks();
        if (ticks != null) {
            Component time = ticks < 0 ? text(player, "infinite") : ticks % 20 == 0
                    ? Component.text(FarmersDelightText.formatDuration(ticks / 20))
                    : field(player, "short_time", decimal(ticks / 20d));
            line = line.appendSpace().append(time);
        }
        if (effect.probability() != null) {
            String chance = BigDecimal.valueOf(effect.probability()).movePointRight(2).stripTrailingZeros().toPlainString();
            line = line.appendSpace().append(Component.text(chance + "%"));
        }
        if (effect.conditional() && !FoodProfiles.DYNAMIC.equals(effect.id())) {
            line = line.appendSpace().append(text(player, "conditional"));
        }
        return field(player, "effect", line);
    }

    static Material material(FoodRegistry.Kind kind) {
        return switch (kind) {
            case HARMFUL -> Material.SPIDER_EYE;
            case BENEFICIAL -> Material.POTION;
            case NEUTRAL -> Material.MILK_BUCKET;
            case CONDITIONAL -> Material.SUSPICIOUS_STEW;
        };
    }

    static Component kind(Player player, FoodRegistry.Kind kind) {
        return text(player, kind.name().toLowerCase(Locale.ROOT));
    }

    static ItemStack effectIcon(FoodIndex index, Player player, String id) {
        var effect = index.data().effects().get(id);
        ItemStack icon = preview(index, player, FoodProfiles.stack(effect.iconItemId()), material(effect.kind()));
        RecipeBookGui.rename(icon, effectName(index, player, id));
        var lore = new ArrayList<Component>();
        lore.add(kind(player, effect.kind()));
        if (effect.description() != null) lore.add(Component.text(effect.description()));
        else if (id.equals("farmersdelight:comfort")) lore.add(text(player, "comfort"));
        else if (id.equals("farmersdelight:nourishment")) lore.add(text(player, "nourishment"));
        else if (FoodProfiles.DYNAMIC.equals(id)) lore.add(text(player, "dynamic"));
        else if (id.startsWith(FoodProfiles.REMOVE)) lore.add(text(player, "remove_detail"));
        else if (FoodProfiles.CLEAR.equals(id)) lore.add(text(player, "clear_detail"));
        else if (FoodProfiles.TELEPORT.equals(id)) lore.add(text(player, "teleport_detail"));
        else if (id.startsWith("minecraft:")) {
            String key = "food.potion." + id.substring("minecraft:".length());
            if (!key.equals(I18n.get(key, player))) lore.add(I18n.getComponent(key, player));
        }
        lore.add(Component.text(id));
        RecipeBookGui.applyLore(icon, lore);
        return icon;
    }

    private static Component effectName(FoodIndex index, Player player, String id) {
        if (id.equals(FoodProfiles.DYNAMIC)) return text(player, "conditional");
        var effect = index.data().effects().get(id);
        if (effect != null && effect.name() != null) return Component.text(effect.name());
        if (id.startsWith(FoodProfiles.REMOVE)) {
            String removed = id.substring(FoodProfiles.REMOVE.length()).replaceFirst("/", ":");
            return field(player, "remove", removed.startsWith("minecraft:")
                    ? Component.translatable("effect." + removed.replace(':', '.')) : Component.text(removed));
        }
        if (FoodProfiles.CLEAR.equals(id)) return text(player, "clear");
        if (FoodProfiles.TELEPORT.equals(id)) return text(player, "teleport");
        if (id.startsWith("minecraft:")) return Component.translatable("effect." + id.replace(':', '.'));
        String translation = index.buffNames().get(id);
        if (translation == null) return Component.text(id);
        String glyph = index.glyphs().get(id);
        Component label = localize(FarmersDelightText.translatable(translation), I18n.getPlayerLocale(player));
        return glyph == null || !index.icons().usePack(player.hasResourcePack())
                ? label : FarmersDelightText.glyph(glyph).appendSpace().append(label);
    }
}
