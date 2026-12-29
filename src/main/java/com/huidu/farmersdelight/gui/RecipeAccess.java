package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.FarmersDelightApi;
import com.huidu.farmersdelight.api.recipe.JumpTarget;
import com.huidu.farmersdelight.api.recipe.RecipeStationType;
import com.huidu.farmersdelight.gui.recipebook.RecipeBookGui;
import com.huidu.farmersdelight.recipe.RecipeDiscoveryManager;
import com.huidu.farmersdelight.recipe.RecipeIds;
import com.huidu.farmersdelight.recipe.SpecialRecipeRegistry;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.Locale;
import java.util.regex.Pattern;

import static com.huidu.farmersdelight.recipe.RecipeDiscoveryManager.TYPE_COOKING_POT;
import static com.huidu.farmersdelight.recipe.RecipeDiscoveryManager.TYPE_CUTTING_BOARD;

/** Stable, untrusted links. Every use is resolved on the viewer's owning thread. */
public final class RecipeAccess {
    private static final Pattern ID = Pattern.compile("(?:[a-z0-9_.-]+:)?[a-z0-9_./-]+");

    private RecipeAccess() {}

    public static boolean valid(String value) {
        return value != null && value.length() <= 100 && ID.matcher(value).matches();
    }

    /** Special entries describe mechanics and items, without a deterministic ingredient list. */
    public static boolean supportsType(String action, String type) {
        if (!valid(type)) return false;
        return switch (action) {
            case "save" -> TYPE_COOKING_POT.equals(type) || TYPE_CUTTING_BOARD.equals(type);
            case "track", "plan" -> !SpecialRecipeRegistry.TYPE_ID.equals(type);
            default -> true;
        };
    }

    public static String typeId(String type) {
        if (type == null) return null;
        type = type.toLowerCase(Locale.ROOT);
        if (RecipeStationType.isCookingPot(type)) return TYPE_COOKING_POT;
        if (RecipeStationType.isCuttingBoard(type)) return TYPE_CUTTING_BOARD;
        return valid(type) ? type : null;
    }

    public static JumpTarget target(String type, String recipe) {
        String id = typeId(type);
        if (id == null || !valid(recipe)) return null;
        var plugin = com.huidu.farmersdelight.api.PluginAccess.pluginOrNull();
        var manager = plugin == null ? null : plugin.getRecipeDiscoveryManager();
        if (manager != null) {
            String stored = manager.canonicalRecipe(id, recipe);
            if (stored != null) {
                if (!matchesNamespace(id, recipe, stored)) return null;
                recipe = stored;
            }
        }
        return valid(recipe) ? new JumpTarget(id, recipe) : null;
    }

    static boolean matchesNamespace(String type, String requested, String stored) {
        return requested.indexOf(':') < 0 || requested.equals(RecipeIds.displayId(type, stored));
    }

    public static boolean permitted(Player player) {
        return player != null && player.hasPermission("farmersdelight.command")
                && player.hasPermission("farmersdelight.command.recipe")
                && player.hasPermission("farmersdelight.command.recipe.view");
    }

    public static boolean canView(Player player, JumpTarget target) {
        if (target == null || !valid(target.typeId()) || !valid(target.recipeId()) || !permitted(player)) return false;
        var plugin = com.huidu.farmersdelight.api.PluginAccess.pluginOrNull();
        if (plugin == null) return false;
        if (SpecialRecipeRegistry.TYPE_ID.equals(target.typeId())) {
            return plugin.getSpecialRecipeRegistry() != null
                    && plugin.getSpecialRecipeRegistry().get(target.recipeId()) != null;
        }
        RecipeDiscoveryManager manager = plugin.getRecipeDiscoveryManager();
        if (manager == null || !manager.isKnownRecipe(target.typeId(), target.recipeId())
                || !manager.isUnlocked(player.getUniqueId(), target.typeId(), target.recipeId())) return false;
        // Group-only recipes need a bound pot. A two-part link must not select a different group.
        return !TYPE_COOKING_POT.equals(target.typeId())
                || plugin.getCookingPotRecipes().getRecipe(target.recipeId()) != null;
    }

    public static boolean open(Player player, JumpTarget target, Runnable onExit) {
        if (!canView(player, target)) return false;
        if (TYPE_COOKING_POT.equals(target.typeId()) || TYPE_CUTTING_BOARD.equals(target.typeId())
                || SpecialRecipeRegistry.TYPE_ID.equals(target.typeId())) {
            return RecipeViewGui.openLinkedRecipe(player, target, onExit);
        }
        var type = FarmersDelightApi.get().recipeType(target.typeId());
        if (type == null || type.recipe(target.recipeId()) == null) return false;
        RecipeBookGui.openRecipe(player, type, target.recipeId(), onExit);
        return true;
    }

    public static ItemStack icon(FarmersDelightPlugin plugin, JumpTarget target) {
        String id = target.recipeId();
        if (TYPE_COOKING_POT.equals(target.typeId())) {
            var recipe = plugin.getCookingPotRecipes().getRecipe(id);
            return recipe == null ? null : recipe.getResult();
        }
        if (TYPE_CUTTING_BOARD.equals(target.typeId())) {
            var recipe = plugin.getCuttingBoardRecipes().getRecipe(id);
            return recipe == null || recipe.results().isEmpty() ? null : recipe.results().getFirst().getItem();
        }
        var type = FarmersDelightApi.get().recipeType(target.typeId());
        var recipe = type == null ? null : type.recipe(id);
        return recipe == null ? null : recipe.icon();
    }
}
