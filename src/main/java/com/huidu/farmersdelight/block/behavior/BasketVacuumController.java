package com.huidu.farmersdelight.block.behavior;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.util.CustomBlockUtils;
import com.huidu.farmersdelight.util.InventoryViewerTracker;
import net.momirealms.craftengine.bukkit.block.entity.SimpleStorageBlockEntityController;
import net.momirealms.craftengine.core.block.ImmutableBlockState;
import net.momirealms.craftengine.core.block.entity.BlockEntity;
import net.momirealms.craftengine.core.block.entity.BlockEntityController;
import net.momirealms.craftengine.core.block.entity.tick.BlockEntityTicker;
import net.momirealms.craftengine.core.world.BlockPos;
import net.momirealms.craftengine.core.world.CEWorld;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.BoundingBox;

import java.util.Collection;
import java.util.Map;

public final class BasketVacuumController extends BlockEntityController {

    private static final int NO_OP_COOLDOWN = 10;
    // Idle baskets re-poll the redstone signal at this cadence. Once a signal is observed the poll tightens
    // to every tick so the basket resumes promptly when the signal drops; the cached state turns the hot
    // isBlockIndirectlyPowered (6-neighbour signal scan) from a per-cooldown-expiry call into ~1/s per
    // idle basket regardless of the configured transfer cooldown.
    private static final int REDSTONE_POLL_INTERVAL = 20;
    private final FarmersDelightPlugin plugin;
    private final int transferCooldownTicks;
    // Controls whether the basket pushes contents into the container it faces. Collection always runs.
    private final boolean eject;
    // Access stays on the owning region tick thread. A negative initial cooldown allows immediate collection.
    private int transferCooldown = -1;
    private boolean poweredByRedstone;
    private int redstonePollTicks;

    public BasketVacuumController(FarmersDelightPlugin plugin, BlockEntity blockEntity, int transferCooldownTicks, boolean eject) {
        super(blockEntity);
        this.plugin = plugin;
        this.transferCooldownTicks = transferCooldownTicks;
        this.eject = eject;
    }

    @Override
    public <C extends BlockEntityController> BlockEntityTicker<C> createBlockEntityTicker(CEWorld world, ImmutableBlockState blockState) {
        return createTickerHelper(BasketVacuumController::tick);
    }

    private static void tick(CEWorld world, BlockPos pos, ImmutableBlockState state, BasketVacuumController controller) {
        controller.vacuum(pos, state);
    }

    private void vacuum(BlockPos pos, ImmutableBlockState state) {
        this.transferCooldown--;

        World world = CustomBlockUtils.getBukkitWorld(this.blockEntity);
        if (world == null) {
            this.transferCooldown = 0;
            return;
        }

        // Poll on a fixed cadence even while the transfer cooldown is running, otherwise a long cooldown
        // delays the redstone check and the "~1/s" comment becomes ~220 ticks for the default setup.
        if (this.poweredByRedstone || ++this.redstonePollTicks >= REDSTONE_POLL_INTERVAL) {
            this.redstonePollTicks = 0;
            this.poweredByRedstone = world.getBlockAt(pos.x(), pos.y(), pos.z()).isBlockIndirectlyPowered();
        }
        if (this.poweredByRedstone) {
            this.transferCooldown = NO_OP_COOLDOWN;
            return;
        }
        if (this.transferCooldown > 0) {
            return;
        }
        this.transferCooldown = 0;

        Inventory inventory = storageInventory();
        if (inventory == null) {
            return;
        }
        // The simple-storage GUI and this tick share the same inventory. Moving items while a player has either
        // side open lets a high-frequency redstone clock interleave a GUI click with the eject/collect, which can
        // duplicate (or delete) the stack that is still displayed. Wait until every viewer has closed.
        if (hasOpenViewer(inventory)) {
            this.transferCooldown = NO_OP_COOLDOWN;
            return;
        }

        BlockFace facing = CustomBlockUtils.getFullFacing(state);
        if (facing == null) {
            return;
        }

        int fx = facing.getModX();
        int fy = facing.getModY();
        int fz = facing.getModZ();

        // The faced cell can belong to another region on Folia when the facing is horizontal; reading its
        // block or container from this region's tick thread throws the ownership check. A vertical facing
        // (the basket default) stays in the same column and is always owned. When the faced cell is not
        // owned here the eject branch has no fallback, so it is skipped and the tick falls through to the
        // collect branch, which vacuums only the basket's own cell.
        boolean facedOwned = true;
        if (eject && (fx != 0 || fz != 0)) {
            Location facedCell = new Location(world, pos.x() + fx, pos.y() + fy, pos.z() + fz);
            facedOwned = plugin.scheduler().isOwnedByCurrentRegion(facedCell);
        }

        if (eject && facedOwned) {
            Inventory target = facedContainerInventory(world, pos.x() + fx, pos.y() + fy, pos.z() + fz);
            if (target != null) {
                // A player with the target container open is another concurrent modifier of that inventory.
                if (hasOpenViewer(target)) {
                    this.transferCooldown = NO_OP_COOLDOWN;
                    return;
                }
                // The faced cell holds a container: push contents into it hopper-style rather than
                // vacuuming. A full basket still reaches this branch, so isFull only gates the collect
                // branch below.
                if (ejectOneItem(inventory, target)) {
                    this.transferCooldown = this.transferCooldownTicks;
                } else {
                    this.transferCooldown = NO_OP_COOLDOWN;
                }
                return;
            }
        }

        if (isFull(inventory)) {
            this.transferCooldown = NO_OP_COOLDOWN;
            return;
        }

        if (collectItems(world, pos, facing, inventory)) {
            this.transferCooldown = this.transferCooldownTicks;
        } else {
            this.transferCooldown = NO_OP_COOLDOWN;
        }
    }

    private static Inventory facedContainerInventory(World world, int x, int y, int z) {
        BlockState facedState = world.getBlockAt(x, y, z).getState(false);
        if (facedState instanceof Container container) {
            return container.getInventory();
        }
        return null;
    }

    /**
     * A basket/container with an open viewer must not be mutated by the region tick: the GUI is handling the same
     * inventory on the player's thread, and the two can otherwise interleave between a stack snapshot and its
     * write-back.
     */
    static boolean hasOpenViewer(Inventory inventory) {
        return InventoryViewerTracker.hasViewer(inventory);
    }

    static boolean ejectOneItem(Inventory source, Inventory target) {
        ItemStack[] contents = source.getStorageContents();
        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack stack = contents[slot];
            if (stack == null || stack.getType().isAir()) {
                continue;
            }
            ItemStack single = stack.clone();
            single.setAmount(1);
            ItemStack[] targetBefore = copyInventoryContents(target.getStorageContents());
            Map<Integer, ItemStack> leftover = target.addItem(single);
            if (!leftover.isEmpty()) {
                continue;
            }
            // Confirm the target really stored this exact item before touching the source. A custom/foreign
            // inventory that reports success without keeping the item would otherwise lose it silently.
            int addedSlot = findAddedSlot(targetBefore, target.getStorageContents(), single);
            if (addedSlot < 0) {
                // addItem claimed success but the diff did not identify a slot. If the target's total count
                // really grew, undo the copy; otherwise do not touch the source. Never leave an unaccounted
                // target copy behind.
                if (countSimilar(target.getStorageContents(), single) > countSimilar(targetBefore, single)) {
                    removeOneFromSlot(target, -1, single);
                }
                continue;
            }
            ItemStack current = source.getItem(slot);
            if (!sameStack(current, stack)) {
                // A GUI click or another plugin changed the slot between the snapshot and this write-back.
                // Undo the target's copy; the next tick retries against the fresh source.
                removeOneFromSlot(target, addedSlot, single);
                continue;
            }
            int remaining = current.getAmount() - 1;
            try {
                if (remaining <= 0) {
                    source.setItem(slot, null);
                } else {
                    ItemStack reduced = current.clone();
                    reduced.setAmount(remaining);
                    source.setItem(slot, reduced);
                }
            } catch (RuntimeException | LinkageError failure) {
                removeOneFromSlot(target, addedSlot, single);
                throw failure;
            }
            return true;
        }
        return false;
    }

    private static boolean sameStack(ItemStack current, ItemStack expected) {
        return current != null
                && !current.getType().isAir()
                && current.isSimilar(expected)
                && current.getAmount() == expected.getAmount();
    }

    private static ItemStack[] copyInventoryContents(ItemStack[] contents) {
        ItemStack[] copy = new ItemStack[contents.length];
        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack item = contents[slot];
            copy[slot] = item == null ? null : item.clone();
        }
        return copy;
    }

    /** Finds the slot whose amount grew by exactly the accepted one-item stack, or -1 when nothing changed. */
    private static int findAddedSlot(ItemStack[] before, ItemStack[] after, ItemStack single) {
        int length = Math.min(before.length, after.length);
        for (int i = 0; i < length; i++) {
            int beforeAmount = before[i] == null ? 0 : before[i].getAmount();
            ItemStack now = after[i];
            if (now != null && !now.getType().isAir() && now.isSimilar(single)
                    && now.getAmount() == beforeAmount + 1) {
                return i;
            }
        }
        return -1;
    }

    private static int countSimilar(ItemStack[] contents, ItemStack single) {
        int total = 0;
        for (ItemStack item : contents) {
            if (item != null && item.isSimilar(single)) {
                total += item.getAmount();
            }
        }
        return total;
    }

    private static void removeOneFromSlot(Inventory target, int slot, ItemStack single) {
        ItemStack current = slot >= 0 ? target.getItem(slot) : null;
        if (current == null || current.getType().isAir() || !current.isSimilar(single)) {
            // The array index may not be addressable on a foreign inventory; find one matching stack instead.
            ItemStack[] contents = target.getStorageContents();
            current = null;
            for (int i = 0; i < contents.length; i++) {
                if (contents[i] != null && contents[i].isSimilar(single) && contents[i].getAmount() > 0) {
                    slot = i;
                    current = contents[i];
                    break;
                }
            }
        }
        if (current == null || current.getType().isAir()) {
            return;
        }
        if (current.getAmount() <= 1) {
            target.setItem(slot, null);
        } else {
            ItemStack reduced = current.clone();
            reduced.setAmount(current.getAmount() - 1);
            target.setItem(slot, reduced);
        }
    }

    private Inventory storageInventory() {
        Inventory[] holder = new Inventory[1];
        this.blockEntity.controller.let(SimpleStorageBlockEntityController.class, c -> holder[0] = c.inventory());
        return holder[0];
    }

    private static boolean isFull(Inventory inventory) {
        for (ItemStack stack : inventory.getStorageContents()) {
            if (stack == null || stack.getType().isAir()) {
                return false;
            }
            if (stack.getAmount() < stack.getMaxStackSize()) {
                return false;
            }
        }
        return true;
    }

    private boolean collectItems(World world, BlockPos pos, BlockFace facing, Inventory inventory) {
        int fx = facing.getModX();
        int fy = facing.getModY();
        int fz = facing.getModZ();
        // A horizontal facing reaches into the neighbouring column, which on Folia can belong to another region;
        // scanning it from this region's tick thread throws the region ownership check. When that cell is not
        // owned here, drop it and scan only the basket's own cell this tick. A vertical facing (the default) stays
        // in the same column and is always owned, so it never pays this check. Paper always reports owned.
        boolean includeFaced = true;
        if (fx != 0 || fz != 0) {
            Location facedCell = new Location(world, pos.x() + fx, pos.y() + fy, pos.z() + fz);
            includeFaced = plugin.scheduler().isOwnedByCurrentRegion(facedCell);
        }
        int rx = includeFaced ? fx : 0;
        int ry = includeFaced ? fy : 0;
        int rz = includeFaced ? fz : 0;
        double minX = pos.x() + Math.min(0, rx);
        double minY = pos.y() + Math.min(0, ry);
        double minZ = pos.z() + Math.min(0, rz);
        double maxX = pos.x() + 1 + Math.max(0, rx);
        double maxY = pos.y() + 1 + Math.max(0, ry);
        double maxZ = pos.z() + 1 + Math.max(0, rz);

        // Query only the vacuum box for dropped items, not the whole chunk's entity list. getNearbyEntities is
        // spatially filtered through the server's entity slices and returns only Item entities in range.
        // The box stays inside the basket's own cell (plus the faced cell only when it is region-owned), so on
        // Folia it never reaches into an unowned region; a region-ownership rejection at a chunk edge is caught
        // and the scan is skipped for this tick.
        BoundingBox box = new BoundingBox(minX, minY, minZ, maxX, maxY, maxZ);
        if (!Bukkit.isOwnedByCurrentRegion(world,
                (int) Math.floor(minX) >> 4, (int) Math.floor(minZ) >> 4,
                (int) Math.floor(maxX) >> 4, (int) Math.floor(maxZ) >> 4)) {
            return false;
        }
        Collection<Entity> entities;
        try {
            entities = world.getNearbyEntities(box, entity -> entity instanceof Item);
        } catch (Exception regionRejected) {
            return false;
        }

        for (Entity entity : entities) {
            Item item = (Item) entity;
            if (!item.isValid() || item.isDead()) {
                continue;
            }
            // Ignore drops with a permanent never-pickup delay, which may be decorations or mechanic markers.
            // Normal drops with a finite delay remain eligible for collection.
            if (item.getPickupDelay() >= Short.MAX_VALUE) {
                continue;
            }
            Location eloc = item.getLocation();
            if (eloc.getX() < minX || eloc.getX() > maxX
                    || eloc.getY() < minY || eloc.getY() > maxY
                    || eloc.getZ() < minZ || eloc.getZ() > maxZ) continue;
            ItemStack stack = item.getItemStack();
            if (stack == null || stack.getType().isAir()) {
                continue;
            }
            Map<Integer, ItemStack> leftover = inventory.addItem(stack.clone());
            if (leftover.isEmpty()) {
                item.remove();
                return true;
            }
            item.setItemStack(leftover.values().iterator().next());
        }
        return false;
    }
}
