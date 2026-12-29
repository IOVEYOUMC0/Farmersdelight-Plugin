package com.huidu.farmersdelight.food;

import com.huidu.farmersdelight.api.FarmersDelightApi;
import com.huidu.farmersdelight.api.item.FarmersDelightItems;
import com.huidu.farmersdelight.api.recipe.FarmersDelightRecipes;
import com.huidu.farmersdelight.api.recipe.JumpTarget;
import com.huidu.farmersdelight.gui.GuiPaging;
import com.huidu.farmersdelight.gui.RecipeAccess;
import com.huidu.farmersdelight.gui.RecipeIngredientIcons;
import com.huidu.farmersdelight.gui.StationInspection;
import com.huidu.farmersdelight.gui.recipebook.RecipeBookGui;
import com.huidu.farmersdelight.recipe.RecipeDiscoveryManager;
import com.huidu.farmersdelight.recipe.RecipeIngredient;
import com.huidu.farmersdelight.util.ItemUtils;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import static com.huidu.farmersdelight.food.FoodMenu.field;
import static com.huidu.farmersdelight.food.FoodMenu.text;

/** Only ids are retained when navigating back from a recipe. The hand and targets are re-read on return. */
final class FoodDetails {
    private static final int SIZE = 27;
    private final FoodInformationService service;

    FoodDetails(FoodInformationService service) { this.service = service; }

    void open(Player player, String id, String permission, Consumer<Player> back, int number) {
        FoodIndex index = service.index();
        if (index == null || !service.access(player, permission)) return;
        boolean held = permission.equals(FoodInformationService.INFO);
        ItemStack item = held ? player.getInventory().getItemInMainHand() : FoodProfiles.stack(id);
        if (id == null || held && !id.equals(FarmersDelightItems.idOf(item))) {
            player.sendMessage(text(player, "expired"));
            return;
        }
        var food = held ? FoodIndex.describe(id, item, service.plugin.getFoodEatListener(),
                index.contributions(), service.options(), index.consumptions().get(id)) : index.data().foods().get(id);
        var locked = service.options().locked();
        if (!held && (food == null || !Boolean.TRUE.equals(food.listed())
                || (locked == FoodOptions.Locked.HIDDEN || locked == FoodOptions.Locked.UNKNOWN)
                && !service.visible(player, food))) {
            player.sendMessage(text(player, "expired"));
            if (back != null) back.accept(player);
            return;
        }
        List<JumpTarget> recipes = food == null ? FarmersDelightApi.get().findRecipesProducing(item) : food.recipes();
        List<JumpTarget> producing = recipes.stream().filter(target -> RecipeAccess.canView(player, target)).toList();
        boolean noAccess = !held && !recipes.isEmpty() && producing.isEmpty();
        List<JumpTarget> using = item == null || !RecipeAccess.permitted(player)
                || noAccess && locked == FoodOptions.Locked.NO_RECIPE ? List.of() : uses(index, player, id, item);
        int pages = GuiPaging.pageCount(producing.size() + using.size(), SIZE);
        int page = GuiPaging.clampPage(number, pages);
        Consumer<Player> draw = p -> open(p, id, permission, back, page);
        FoodMenu menu = new FoodMenu(index, permission, GuiPaging.withPageInfo(text(player, "detail_title"), page + 1, pages), draw);
        menu.pager(player, page, pages, (p, next) -> open(p, id, permission, back, next), back);
        ItemStack icon;
        if (held && !FoodProfiles.supportsProfile(id)) {
            icon = new ItemStack(item.getType());
            RecipeBookGui.rename(icon, service.localizedPreview(FarmersDelightItems.displayNameOf(item, player), player));
        } else if (!held && food != null && id.equals(food.displayItemId())) {
            icon = FoodLore.icon(index, player, id, food, item);
        } else {
            icon = FoodLore.icon(index, player, food == null ? id : food.displayItemId(), food);
        }
        List<Component> lore = new ArrayList<>();
        var history = food == null ? null : service.history(player);
        if (food != null) {
            if (food.displayName() != null) RecipeBookGui.rename(icon, Component.text(food.displayName()));
            lore.addAll(FoodLore.lines(index, player, food, history));
            if (noAccess && locked == FoodOptions.Locked.FULL) lore.add(text(player, "locked_recipe"));
        }
        if (item != null) lore.addAll(StationInspection.knifeInfo(player, item));
        lore.add(Component.text(id));
        RecipeBookGui.applyLore(icon, lore);
        menu.set(4, icon, null);
        var tags = new LinkedHashSet<String>();
        if (food != null) tags.addAll(food.tags());
        if (item != null) tags.addAll(ItemUtils.isCustomItem(item) ? ItemUtils.getItemTagIds(item) : ItemUtils.getAllItemTagIds(item));
        if (!tags.isEmpty()) {
            var tagIcon = new ItemStack(Material.NAME_TAG);
            RecipeBookGui.rename(tagIcon, text(player, "tags"));
            RecipeBookGui.applyLore(tagIcon, tags.stream().sorted().limit(24).<Component>map(Component::text).toList());
            menu.set(2, tagIcon, null);
        }
        if (!using.isEmpty()) {
            var alternatives = alternatives(item, using);
            if (!alternatives.isEmpty()) {
                var swaps = new ItemStack(Material.BUNDLE);
                RecipeBookGui.rename(swaps, text(player, "alternative"));
                RecipeBookGui.applyLore(swaps, List.copyOf(alternatives));
                menu.set(6, swaps, null);
            }
        }
        if (!producing.isEmpty()) menu.button(11, Material.CRAFTING_TABLE, field(player, "produce", producing.size()), null);
        if (!using.isEmpty()) menu.button(15, Material.CAULDRON, field(player, "uses", using.size()), null);
        if (using.isEmpty() && producing.isEmpty()) menu.button(31, Material.PAPER, text(player, "no_recipes"), null);
        int start = GuiPaging.startIndex(page, SIZE);
        for (int i = start; i < Math.min(start + SIZE, producing.size() + using.size()); i++) {
            boolean source = i < producing.size();
            JumpTarget target = source ? producing.get(i) : using.get(i - producing.size());
            ItemStack result = RecipeAccess.icon(service.plugin, target);
            var output = result == null ? null : index.data().foods().get(FarmersDelightItems.idOf(result));
            ItemStack card = FoodLore.preview(index, player, result,
                    output == null ? Material.BOOK : FoodLore.fallback(output.category(), result.getType()));
            RecipeBookGui.applyLore(card, List.of(text(player, source ? "source_recipe" : "usage_recipe"),
                    field(player, "station", target.typeId()), Component.text(target.recipeId())));
            menu.set(i - start + 18, card, (p, right) -> {
                if (!RecipeAccess.open(p, target, () -> draw.accept(p))) p.sendMessage(text(p, "expired"));
            });
        }
        service.show(player, menu, history);
    }

    private List<JumpTarget> uses(FoodIndex index, Player player, String id, ItemStack item) {
        var targets = new LinkedHashSet<JumpTarget>();
        for (var target : FarmersDelightRecipes.findRecipesUsing(item)) {
            if (RecipeAccess.canView(player, target)) targets.add(target);
        }
        for (var target : index.addonUses().getOrDefault(id, List.of())) {
            if (!RecipeAccess.canView(player, target)) continue;
            try {
                var recipe = service.plugin.getRecipeDiscoveryManager().planningRecipe(target);
                if (recipe == null) {
                    var type = FarmersDelightApi.get().recipeType(target.typeId());
                    if (type != null) recipe = type.recipe(target.recipeId());
                }
                if (recipe != null && recipe.inputs().stream().anyMatch(item::isSimilar)) targets.add(target);
            } catch (RuntimeException | LinkageError unavailable) {
                // Ignore an unavailable provider. Native and other addon usages are still valid.
            }
        }
        return List.copyOf(targets);
    }

    private Set<Component> alternatives(ItemStack item, List<JumpTarget> using) {
        var result = new LinkedHashSet<Component>();
        var checked = new LinkedHashSet<RecipeIngredient>();
        for (var target : using) {
            boolean pot = RecipeDiscoveryManager.TYPE_COOKING_POT.equals(target.typeId());
            List<RecipeIngredient> ingredients;
            if (pot) {
                var recipe = service.plugin.getCookingPotRecipes().getRecipe(target.recipeId());
                if (recipe == null) continue;
                ingredients = recipe.getIngredients();
            } else if (RecipeDiscoveryManager.TYPE_CUTTING_BOARD.equals(target.typeId())) {
                var recipe = service.plugin.getCuttingBoardRecipes().getRecipe(target.recipeId());
                if (recipe == null) continue;
                ingredients = List.of(recipe.getInput());
            } else continue;
            for (var ingredient : ingredients) {
                if (ingredient instanceof RecipeIngredient.Item || !checked.add(ingredient)) continue;
                boolean matches = pot ? service.plugin.getCookingPotRecipes().matchesIngredient(item, ingredient)
                        : service.plugin.getCuttingBoardRecipes().matchesIngredient(item, ingredient);
                if (!matches) continue;
                List<ItemStack> options = ingredient instanceof RecipeIngredient.Tag tag
                        ? RecipeIngredientIcons.resolveTagIngredientOptionsPreview(tag, 9)
                        : RecipeIngredientIcons.resolveIngredientOptions(ingredient);
                for (var option : options) {
                    if (!item.isSimilar(option)) result.add(FarmersDelightItems.translatableDisplayNameOfNoAnvilOf(option));
                    if (result.size() >= 8) return result;
                }
            }
        }
        return result;
    }
}
