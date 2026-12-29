package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.block.behavior.CookingPotBlockBehavior;
import com.huidu.farmersdelight.block.behavior.CookingPotBlockEntity;
import com.huidu.farmersdelight.api.FarmersDelightApi;
import com.huidu.farmersdelight.api.recipe.JumpTarget;
import com.huidu.farmersdelight.api.recipe.RecipeType;
import com.huidu.farmersdelight.recipe.CookingPotRecipe;
import com.huidu.farmersdelight.recipe.CuttingBoardRecipe;
import com.huidu.farmersdelight.recipe.RecipeIngredient;
import com.huidu.farmersdelight.recipe.SpecialRecipeRegistry;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

// Pure gameplay queries the recipe-list/detail pages need: which recipes the viewer can actually craft
// right now, and which recipe (if any) produces a clicked display item (linked-recipe navigation). No
// inventory rendering or GUI state -- the gui hands in the viewer plus the pot it was opened at. Kept as
// a stateless helper so craftability is decoupled from the draw/click state machine.
final class RecipeCraftability {

    record LinkedRecipe(String recipeId, boolean cookingPot) {
    }

    // A linked jump that resolves to an addon workstation recipe (keg, BBQ station, ...) instead of FD's
    // own pot/board. The target lives in the addon's RecipeType, so the jump hands off to its book view.
    record LinkedAddonRecipe(RecipeType type, String recipeId) {
    }

    String findSpecialRecipe(ItemStack item) {
        SpecialRecipeRegistry registry = plugin.getSpecialRecipeRegistry();
        return registry == null ? null : registry.findLinkedRecipe(item);
    }

    private final FarmersDelightPlugin plugin;
    private final Location cookingPotLocation;
    private final String recipeGroupId;

    RecipeCraftability(FarmersDelightPlugin plugin, Location cookingPotLocation, String recipeGroupId) {
        this.plugin = plugin;
        this.cookingPotLocation = cookingPotLocation;
        this.recipeGroupId = recipeGroupId;
    }

    List<CookingPotRecipe> filterCraftableCookingPotRecipes(List<CookingPotRecipe> recipes, Player player, boolean missingOne) {
        if (cookingPotLocation != null && !plugin.scheduler().isOwnedByCurrentRegion(cookingPotLocation)) {
            return List.of();
        }
        CookingPotBlockEntity entity = cookingPotLocation == null ? null : CookingPotBlockBehavior.getBlockEntity(cookingPotLocation);
        if (cookingPotLocation != null && entity == null) return List.of();
        var policy = IngredientPolicy.forPlayer(player);
        if (entity != null && policy.protects() && !policy.canChangePot(entity.getLayout(), entity.getInventory())) return List.of();
        List<ItemStack> inputs = PotIngredientPlan.inputs(entity);
        var preferred = policy.priority(inputs);
        ItemStack[] storage = player.getInventory().getStorageContents();
        int storageLimit = player.getInventory().getMaxStackSize();
        List<ItemStack> backpack = Arrays.stream(storage).filter(policy::allowed).toList();
        List<ItemStack> available = new ArrayList<>(inputs.size() + backpack.size());
        List<ItemStack> refunds = new ArrayList<>(inputs.size());
        int capacity = entity == null ? 0 : entity.getLayout().inputSlots().length;
        // Serving containers are independent of cooking.
        var matches = PotIngredientPlan.memo(plugin.getCookingPotRecipes(), policy);
        List<CookingPotRecipe> craftableRecipes = new ArrayList<>();
        for (CookingPotRecipe recipe : recipes) {
            if (recipe == null || (entity != null && recipe.getIngredients().size() > capacity)) continue;
            available.clear();
            refunds.clear();
            for (ItemStack input : inputs) {
                if (PotIngredientPlan.matchesAny(recipe.getIngredients(), input, matches)) available.add(input);
                else refunds.add(input);
            }
            int kept = available.size();
            available.addAll(backpack);
            var plan = PotIngredientPlan.firstBatch(recipe.getIngredients(), available, kept, matches,
                    ItemStack::getAmount, missingOne, preferred);
            if (plan == null || plan.missing().size() != (missingOne ? 1 : 0)) continue;
            if (entity != null && !fits(plan, kept, available, capacity)) {
                if (preferred == null) continue;
                var normal = PotIngredientPlan.firstBatch(recipe.getIngredients(), available, kept, matches,
                        ItemStack::getAmount, missingOne);
                if (normal == null || normal.missing().size() != plan.missing().size()
                        || !fits(normal, kept, available, capacity)) continue;
            }
            if (!refunds.isEmpty()) {
                ItemStack[] bag = storage.clone();
                if (!refunds.stream().allMatch(input -> PotFillPlan.refund(bag, input, storageLimit))) continue;
            }
            craftableRecipes.add(recipe);
        }
        return craftableRecipes;
    }

    private static boolean fits(PotIngredientPlan<RecipeIngredient> plan, int kept,
                                List<ItemStack> available, int capacity) {
        int needed = 0;
        for (int source : plan.sources()) if (source >= kept) needed++;
        if (needed <= capacity - kept) return true;
        ItemStack[] simulation = new ItemStack[capacity];
        for (int i = 0; i < kept; i++) simulation[i] = available.get(i);
        for (int source : plan.sources()) {
            if (source >= kept && !PotFillPlan.insert(simulation, available.get(source))) {
                return false;
            }
        }
        return true;
    }

    List<CuttingBoardRecipe> filterCraftableCuttingBoardRecipes(List<CuttingBoardRecipe> recipes, Player player) {
        List<ItemStack> available = Arrays.stream(player.getInventory().getStorageContents())
                .filter(Objects::nonNull)
                .filter(item -> !item.isEmpty())
                .toList();
        var policy = IngredientPolicy.forPlayer(player);
        return plugin.getCuttingBoardRecipes().filterCraftable(recipes, available, policy::accepts);
    }

    LinkedRecipe findLinkedRecipe(ItemStack item, boolean cookingPotMode) {
        if (item == null || item.getType().isAir()) {
            return null;
        }

        if (cookingPotMode) {
            LinkedRecipe linked = findCookingPotRecipeByResult(item);
            if (linked != null) {
                return linked;
            }
            return findCuttingBoardRecipeByResult(item);
        }

        LinkedRecipe linked = findCuttingBoardRecipeByResult(item);
        if (linked != null) {
            return linked;
        }
        return findCookingPotRecipeByResult(item);
    }

    private LinkedRecipe findCookingPotRecipeByResult(ItemStack item) {
        // O(1) reverse result index instead of scanning every recipe. First match wins, as before.
        for (CookingPotRecipe recipe : plugin.getCookingPotRecipes().getRecipesProducing(item)) {
            if (recipeGroupId == null
                    || plugin.getCookingPotRecipes().getRecipe(recipeGroupId, recipe.getId()) != null
                    || plugin.getCookingPotRecipes().getRecipe(recipe.getId()) != null) {
                return new LinkedRecipe(recipe.getId(), true);
            }
        }
        return null;
    }

    private LinkedRecipe findCuttingBoardRecipeByResult(ItemStack item) {
        for (CuttingBoardRecipe recipe : plugin.getCuttingBoardRecipes().getRecipesProducing(item)) {
            return new LinkedRecipe(recipe.getId(), false);
        }
        return null;
    }

    // Finds an addon workstation recipe (keg, BBQ station, crab trap, ...) whose result matches the item.
    // FD's own pot/board indexes never contain these, so linked jumps fall back here and hand off to the
    // addon RecipeBook view. First registered match wins, matching the pot/board first-match policy.
    LinkedAddonRecipe findLinkedAddonRecipe(ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return null;
        }
        FarmersDelightApi api = FarmersDelightApi.get();
        for (JumpTarget target : api.findRecipesProducing(item)) {
            RecipeType type = api.recipeType(target.typeId());
            if (type != null) {
                return new LinkedAddonRecipe(type, target.recipeId());
            }
        }
        return null;
    }
}
