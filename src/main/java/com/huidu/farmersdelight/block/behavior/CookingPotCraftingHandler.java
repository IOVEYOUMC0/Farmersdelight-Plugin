package com.huidu.farmersdelight.block.behavior;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.recipe.IngredientMatching;
import com.huidu.farmersdelight.recipe.CookingPotRecipe;
import com.huidu.farmersdelight.recipe.CookingPotRecipeManager;
import com.huidu.farmersdelight.util.CustomBlockUtils;
import com.huidu.farmersdelight.util.ItemUtils;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import com.huidu.farmersdelight.storage.StationDropRecovery;
import com.huidu.farmersdelight.api.util.ItemDelivery;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.List;

public class CookingPotCraftingHandler {

    private final CookingPotBlockEntity entity;

    public CookingPotCraftingHandler(CookingPotBlockEntity entity) {
        this.entity = entity;
    }

    // Lock-safe entry: inventory mutation stays under the entity monitor; world drops happen after it is released.
    public void consumeIngredients(CookingPotRecipe recipe, World world, Location blockLoc) {
        if (recipe == null) return;
        List<ItemStack> remainders;
        synchronized (entity.getLock()) {
            Consumption consumption = prepareConsumption(recipe);
            if (consumption == null) return;
            remainders = consumeIngredientsInternal(consumption);
        }
        entity.syncWorldlyContainer();
        ejectRemainders(world, blockLoc, remainders);
    }

    // Caller must hold the entity's inventory monitor (used both by consumeIngredients and by the
    // finish-cooking path that already owns the lock).
    Consumption prepareConsumption(CookingPotRecipe recipe) {
        if (recipe == null) return null;
        ItemStack[] inventory = entity.getInventoryInternal();
        int[] slots = entity.getLayout().inputSlotsInternal();

        List<ItemStack> available = new ArrayList<>(slots.length);
        for (int slot : slots) {
            available.add(inventory[slot]);
        }
        // The entity already carries the plugin it was created with, so this handler takes it from there.
        FarmersDelightPlugin plugin = entity.plugin();
        var recipes = plugin == null ? null : plugin.getCookingPotRecipes();
        if (recipes == null) return null;
        int[] assignment = assignConsumption(recipe, available, recipes);
        if (assignment == null) return null;

        int[] consume = new int[slots.length];
        List<ItemStack> remainders = new ArrayList<>();

        for (int idx : assignment) {
            ItemStack slotItem = inventory[slots[idx]];
            ItemStack remainder = getCraftingRemainder(slotItem, recipe);
            if (remainder != null && !remainder.getType().isAir()) {
                remainders.add(remainder);
            }
            consume[idx]++;
        }
        return new Consumption(consume, remainders);
    }

    /** Assign one slot per ingredient first, then allow stacks for overlapping requirements. */
    public static int[] assignConsumption(CookingPotRecipe recipe, List<ItemStack> available,
                                          CookingPotRecipeManager recipes) {
        int[] assignment = IngredientMatching.assignIngredients(
                recipe.getIngredients(), available, recipes::matchesIngredient,
                item -> item == null || item.isEmpty() ? 0 : 1);
        if (assignment != null) return assignment;
        return IngredientMatching.assignIngredients(
                recipe.getIngredients(), available, recipes::matchesIngredient,
                item -> item == null || item.isEmpty() ? 0 : item.getAmount());
    }

    record Consumption(int[] amounts, List<ItemStack> remainders) {
        Consumption {
            amounts = amounts.clone();
            remainders = copyStacks(remainders);
        }

        @Override
        public int[] amounts() {
            return amounts.clone();
        }

        @Override
        public List<ItemStack> remainders() {
            return copyStacks(remainders);
        }

        private static List<ItemStack> copyStacks(List<ItemStack> stacks) {
            List<ItemStack> copy = new ArrayList<>(stacks.size());
            for (ItemStack stack : stacks) {
                copy.add(stack == null ? null : stack.clone());
            }
            return List.copyOf(copy);
        }
    }

    // Preparation and application must share the inventory lock with result insertion.
    List<ItemStack> consumeIngredientsInternal(Consumption consumption) {
        ItemStack[] inventory = entity.getInventoryInternal();
        int[] slots = entity.getLayout().inputSlotsInternal();
        int[] consume = consumption.amounts();
        for (int idx = 0; idx < slots.length; idx++) {
            if (consume[idx] == 0) continue;
            int i = slots[idx];
            ItemStack slotItem = inventory[i];
            int newAmount = slotItem.getAmount() - consume[idx];
            if (newAmount <= 0) {
                entity.setSlot(i, null);
            } else {
                slotItem.setAmount(newAmount);
                entity.bumpInventoryVersion();
            }
        }
        return consumption.remainders();
    }

    /**
     * What the consumed ingredient leaves behind when cooking finishes. The shared resolver (ItemUtils) covers,
     * in order: the container-returns map, the item's own CE craft-remainder for this recipe, its use-remainder
     * component, the vanilla crafting remainder of its material and the bucket/bottle fallback; a CE item is no
     * longer dropped just because it is absent from container-returns. The ingredient table below only adds the
     * cooking-pot specific entries vanilla declares no remainder for (fish buckets, stews, potions).
     */
    public static ItemStack getCraftingRemainder(ItemStack item, CookingPotRecipe recipe) {
        ItemStack remainder = ItemUtils.craftingRemainderOf(item, recipe == null ? null : recipe.getId());
        if (remainder != null && !remainder.getType().isAir()) {
            return remainder;
        }
        return CookingPotIngredientRemainders.getRemainder(item, 1);
    }

    private void deliverRemainder(World world, Location at, ItemStack stack, Vector velocity) {
        var outcome = ItemDelivery.spawn(world, at, stack, velocity);
        if (outcome != ItemDelivery.Outcome.ACCEPTED) {
            StationDropRecovery.archiveDelivery(entity.plugin(), at, null, stack, stack.getAmount());
        }
    }

    void ejectRemainders(World world, Location blockLoc, List<ItemStack> remainders) {
        if (world == null || blockLoc == null || remainders == null || remainders.isEmpty()) {
            return;
        }
        BlockFace facing = CustomBlockUtils.getFacing(blockLoc.getBlock());
        BlockFace eject = counterClockwise(facing);
        if (eject == null) {
            Location dropLoc = blockLoc.clone().add(0.5, 0.7, 0.5);
            for (ItemStack r : remainders) {
                deliverRemainder(world, dropLoc, r, null);
            }
            return;
        }
        double dx = eject.getModX();
        double dz = eject.getModZ();
        Location ejectLoc = blockLoc.clone().add(0.5 + dx * 0.25, 0.7, 0.5 + dz * 0.25);
        Vector velocity = new Vector(dx * 0.08, 0.25, dz * 0.08);
        for (ItemStack r : remainders) {
            deliverRemainder(world, ejectLoc, r, velocity);
        }
    }

    private static BlockFace counterClockwise(BlockFace facing) {
        if (facing == null) return null;
        return switch (facing) {
            case NORTH -> BlockFace.WEST;
            case WEST  -> BlockFace.SOUTH;
            case SOUTH -> BlockFace.EAST;
            case EAST  -> BlockFace.NORTH;
            default    -> null;
        };
    }
}
