package com.huidu.farmersdelight.util.compat;

import com.huidu.farmersdelight.block.behavior.CookingPotBlockBehavior;
import com.huidu.farmersdelight.block.behavior.CookingPotBlockEntity;
import com.huidu.farmersdelight.gui.IngredientPolicy;
import com.huidu.farmersdelight.recipe.PotIngredientFillPlan;
import com.huidu.farmersdelight.util.ItemUtils;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.ArrayList;
import java.util.List;

/**
 * Plans a recorded recipe on detached stacks and uses the same validated transfer as the pot GUI.
 */
public final class KaleidoscopePotFill {

    private KaleidoscopePotFill() {
    }

    /**
     * Fills the pot when the plan allows it, otherwise reports why. Returns null when the caller should fall
     * through to the normal interaction (the player is not on the region that owns their inventory).
     */
    public static PotIngredientFillPlan.Result fill(Player player, ItemStack recipeItem, CookingPotBlockEntity pot) {
        if (player == null || pot == null || !Bukkit.isOwnedByCurrentRegion(player)) {
            return null;
        }
        var world = pot.getWorld();
        var key = pot.getPosKey();
        if (world == null || world != player.getWorld() || !Bukkit.isOwnedByCurrentRegion(world, key.x() >> 4, key.z() >> 4)
                || !world.isChunkLoaded(key.x() >> 4, key.z() >> 4)) return PotIngredientFillPlan.Result.INVALID_RECIPE;
        var location = key.toLocation(world);
        var behavior = CookingPotBlockBehavior.getBlockBehavior(location);
        if (behavior == null || CookingPotBlockBehavior.getBlockEntity(location) != pot) {
            return PotIngredientFillPlan.Result.INVALID_RECIPE;
        }
        List<String> requested = KaleidoscopeCompat.ingredients(recipeItem);
        if (requested.isEmpty()) {
            return PotIngredientFillPlan.Result.INVALID_RECIPE;
        }

        PlayerInventory inventory = player.getInventory();
        var policy = IngredientPolicy.forPlayer(player);
        long version = pot.getInventoryVersion();
        var layout = pot.getLayout();
        ItemStack[] next = pot.getInventory();
        if (layout.size() != next.length || !policy.canChangePot(layout, next)) {
            return PotIngredientFillPlan.Result.OTHER_INGREDIENTS;
        }
        ItemStack[] storage = inventory.getStorageContents();
        ItemStack[] before = new ItemStack[storage.length + 1];
        List<PotIngredientFillPlan.PlayerSlot> playerSlots = new ArrayList<>(before.length);
        for (int i = 0; i < before.length; i++) {
            ItemStack item = ItemUtils.cloneOrNull(i == storage.length ? inventory.getItemInOffHand() : storage[i]);
            before[i] = item;
            if (!policy.allowed(item)) {
                continue;
            }
            playerSlots.add(new PotIngredientFillPlan.PlayerSlot(
                    i, ItemUtils.resolveItemId(item), item.getAmount()));
        }
        int[] inputSlots = layout.inputSlots();
        List<String> potIds = new ArrayList<>(inputSlots.length);
        for (int slot : inputSlots) {
            potIds.add(ItemUtils.resolveItemId(next[slot]));
        }
        PotIngredientFillPlan.Plan plan = PotIngredientFillPlan.prepare(requested, playerSlots, potIds);
        if (plan.result() != PotIngredientFillPlan.Result.FILLED) {
            return plan.result();
        }

        ItemStack[] after = before.clone();
        for (PotIngredientFillPlan.Move move : plan.moves()) {
            int source = playerSlots.get(move.playerIndex()).slot();
            int target = inputSlots[move.potIndex()];
            ItemStack current = after[source];
            if (current == null || current.isEmpty() || next[target] != null && !next[target].isEmpty()) {
                return PotIngredientFillPlan.Result.MISSING_ITEMS;
            }
            ItemStack unit = current.clone();
            unit.setAmount(1);
            next[target] = unit;
            if (current.getAmount() == 1) after[source] = null;
            else {
                after[source] = current.clone();
                after[source].setAmount(current.getAmount() - 1);
            }
        }

        if (!behavior.canPlayerOpen(player, location.getBlock()) || !player.isOnline()
                || player.getWorld() != world || !layout.equals(pot.getLayout()) || !policy.isCurrent()
                || !behavior.commitRecordedFill(pot, version, next, player, before, after)) {
            return PotIngredientFillPlan.Result.MISSING_ITEMS;
        }
        CookingPotBlockBehavior.saveBlockEntityData(world, key);
        return PotIngredientFillPlan.Result.FILLED;
    }

    /** The message key for a failed or finished fill; the keys live in the two plugin locale files. */
    public static String messageKey(PotIngredientFillPlan.Result result) {
        return switch (result) {
            case FILLED -> "compat.kaleidoscope.auto_fill.filled";
            case ALREADY_FILLED -> "compat.kaleidoscope.auto_fill.already_filled";
            case MISSING_ITEMS -> "compat.kaleidoscope.auto_fill.missing_items";
            case NO_SPACE -> "compat.kaleidoscope.auto_fill.no_space";
            case OTHER_INGREDIENTS -> "compat.kaleidoscope.auto_fill.other_ingredients";
            case INVALID_RECIPE -> "compat.kaleidoscope.auto_fill.invalid_recipe";
        };
    }

}
