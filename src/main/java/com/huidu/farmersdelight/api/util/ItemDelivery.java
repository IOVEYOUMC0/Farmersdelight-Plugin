package com.huidu.farmersdelight.api.util;

import com.huidu.farmersdelight.api.FarmersDelightApi;
import com.huidu.farmersdelight.api.PluginAccess;
import com.huidu.farmersdelight.storage.StationDropRecovery;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.util.Vector;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.Map;
import java.util.function.Consumer;

/**
 * Hands a stack back to a player and drops whatever does not fit. Every station that lets a player take an
 * item out (or that cancels a craft already paid for) needs the same "add, then drop the overflow" step, and
 * the drop point differs per station: at the player, at the block centre, or at a station-specific offset.
 * The caller owns the drop point, and Folia requires the drop to run on the thread that owns that location,
 * so these methods must be invoked from that region's own scheduler. A drop refused by another plugin is
 * reported once per player.
 */
public final class ItemDelivery {

    // A plugin that vetoes item spawns turns every full-inventory hand-back into the same lost item; report once
    // per player per cooldown instead of on every attempt.
    private static final WarningThrottle REJECTED_DROPS = new WarningThrottle();

    private ItemDelivery() {
    }

    /** Adds the stack to the player's inventory, dropping anything that does not fit at the player. */
    public static void giveOrDrop(Player player, ItemStack item) {
        give(player, item, leftover -> deliverOrWarn(player, player.getLocation(), leftover));
    }

    /** Adds the stack to the player's inventory, dropping anything that does not fit at the given point. */
    public static void giveOrDrop(Player player, Location dropAt, ItemStack item) {
        Location at = dropAt == null ? player.getLocation() : dropAt;
        give(player, item, leftover -> deliverOrWarn(player, at, leftover));
    }

    /**
     * False allows a full source refund. A conflicting partial delivery commits the source
     * and archives only its undelivered remainder for reconciliation.
     */
    public static boolean tryGiveOrDrop(Player player, Location dropAt, ItemStack item) {
        return giveOrDropWithReceipt(player, dropAt, item) != Outcome.REFUSED;
    }

    /**
     * Requires item-delivery-outcomes. Only ACCEPTED confirms the full delivery. Refund only on REFUSED.
     * UNKNOWN preserves live inventory changes and records the outstanding stack for manual review.
     */
    public static Outcome giveOrDropWithReceipt(Player player, Location dropAt, ItemStack item) {
        if (player == null) return Outcome.REFUSED;
        return switch (giveWithReceipt(player, player.getInventory(), dropAt, item, false)) {
            case COMPLETE -> Outcome.ACCEPTED;
            case REFUSED -> Outcome.REFUSED;
            case REVIEW -> Outcome.UNKNOWN;
        };
    }

    /** REFUSED permits a refund. UNKNOWN requires reconciliation without automatic replay. */
    public enum Outcome { ACCEPTED, REFUSED, UNKNOWN }

    /**
     * Spawns one stack on its owning region. Null velocity uses natural scatter.
     * The caller owns compensation and must archive UNKNOWN without retrying.
     */
    public static Outcome spawn(World world, Location at, ItemStack stack, Vector velocity) {
        if (world == null || at == null || stack == null || stack.isEmpty()) return Outcome.REFUSED;
        return spawn(world, at, stack, velocity, false);
    }

    private static Outcome spawn(World world, Location at, ItemStack stack, Vector velocity, boolean propagateFailure) {
        stack = stack.clone();
        Item[] seen = new Item[1];
        Item result;
        try {
            result = velocity == null
                    ? world.dropItemNaturally(at.clone(), stack.clone(), item -> seen[0] = item)
                    : world.dropItem(at.clone(), stack.clone(), item -> {
                        seen[0] = item;
                        item.setVelocity(velocity.clone());
                    });
        } catch (RuntimeException | LinkageError failure) {
            result = seen[0];
            if (propagateFailure && (result == null || !result.isValid())) throw failure;
            if (result == null) return Outcome.UNKNOWN;
        }
        try {
            if (result == null) result = seen[0];
            if (result == null) return Outcome.REFUSED;
            if (seen[0] != null && result != seen[0]) return Outcome.UNKNOWN;
            ItemStack actual = result.getItemStack();
            if (actual == null || actual.getAmount() != stack.getAmount() || !stack.isSimilar(actual)) {
                return Outcome.UNKNOWN;
            }
            return result.isValid() ? Outcome.ACCEPTED : Outcome.REFUSED;
        } catch (RuntimeException | LinkageError failure) {
            return Outcome.UNKNOWN;
        }
    }

    private enum Receipt { COMPLETE, REFUSED, REVIEW }

    /** Settles one reserved ingredient. Only a verified complete serving earns success feedback. */
    public static boolean settleHandheld(Player player, PlayerInventory source, int slot,
                                          ItemStack before, ItemStack output, boolean paid) {
        Location at = player.getLocation();
        Receipt receipt;
        try {
            receipt = giveWithReceipt(player, source, at, output, true);
        } catch (RolledBack failure) {
            if (paid) refundIngredient(player, source, slot, before, at);
            if (failure.getCause() instanceof LinkageError error) throw error;
            throw (RuntimeException) failure.getCause();
        } catch (RuntimeException | LinkageError uncertain) {
            archive(at, player.getUniqueId(), output);
            throw uncertain;
        }
        if (paid && receipt == Receipt.REFUSED) refundIngredient(player, source, slot, before, at);
        return receipt == Receipt.COMPLETE;
    }

    private static void refundIngredient(Player player, PlayerInventory source, int slot, ItemStack before, Location at) {
        ItemStack current = source.getItem(slot);
        int remaining = before.getAmount() - 1;
        if (remaining == 0 ? current == null || current.isEmpty()
                : current != null && current.getAmount() == remaining && before.isSimilar(current)) {
            source.setItem(slot, before.clone());
        } else {
            StationDropRecovery.archiveDelivery(PluginAccess.pluginOrNull(), at, player.getUniqueId(), before, 1);
        }
    }

    private static final class RolledBack extends RuntimeException {
        RolledBack(Throwable cause) { super(cause); }
    }

    private static Receipt giveWithReceipt(Player player, PlayerInventory inventory, Location dropAt,
                                           ItemStack item, boolean handheld) {
        if (player == null || item == null || item.isEmpty()) return Receipt.REFUSED;
        // A caller can pass a live mirror. Neither the insertion nor a spawn callback owns our receipt.
        item = item.clone();
        // Bukkit storage entries may be live mirrors. Only empty or matching slots can accept this stack.
        ItemStack[] before = inventory.getStorageContents();
        int[] amounts = new int[before.length];
        for (int i = 0; i < before.length; i++) {
            ItemStack stack = before[i];
            amounts[i] = stack == null || stack.isEmpty() ? 0 : item.isSimilar(stack) ? stack.getAmount() : -1;
        }
        ItemStack overflow;
        try {
            Map<Integer, ItemStack> leftovers = inventory.addItem(item.clone());
            overflow = leftovers.get(0);
        } catch (RuntimeException | LinkageError failure) {
            Insertion insertion = Insertion.capture(inventory, amounts, item);
            if (insertion.rollbackOrArchive(player, inventory, dropAt, item, item.getAmount() - insertion.inserted())) {
                return Receipt.REVIEW;
            }
            if (handheld) throw new RolledBack(failure);
            return Receipt.REFUSED;
        }
        if (overflow == null || overflow.isEmpty()) return Receipt.COMPLETE;
        Location at = dropAt;
        int remainder = overflow.getAmount();
        Insertion insertion = remainder < item.getAmount() ? Insertion.capture(inventory, amounts, item) : null;
        if (at == null) at = player.getLocation();
        if (at != null && at.getWorld() != null) {
            var outcome = spawn(at.getWorld(), at, overflow, null);
            if (outcome == Outcome.ACCEPTED) return Receipt.COMPLETE;
            if (outcome == Outcome.UNKNOWN) {
                archive(at, player.getUniqueId(), overflow);
                return Receipt.REVIEW;
            }
        }
        if (insertion != null && insertion.rollbackOrArchive(player, inventory, at, item, remainder)) return Receipt.REVIEW;
        if (!handheld && REJECTED_DROPS.allow("item-delivery", player.getUniqueId().toString())) {
            Location point = at;
            ItemStack request = item;
            Bukkit.getLogger().warning(() -> FarmersDelightApi.consoleMessage("plugin.item_delivery_refused",
                    "player", player.getName(), "pos", String.valueOf(point),
                    "item", remainder + "x " + request.getType()));
        }
        return Receipt.REFUSED;
    }

    private record Insertion(int[] before, int[] after, int inserted) {
        static Insertion capture(PlayerInventory inventory, int[] before, ItemStack item) {
            ItemStack[] contents = inventory.getStorageContents();
            int[] after = new int[before.length];
            int inserted = 0;
            for (int i = 0; i < Math.min(before.length, contents.length); i++) {
                ItemStack stack = contents[i];
                if (before[i] >= 0 && stack != null && stack.getAmount() > before[i] && item.isSimilar(stack)) {
                    after[i] = stack.getAmount();
                    inserted += after[i] - before[i];
                }
            }
            return new Insertion(before, after, inserted);
        }

        boolean rollbackOrArchive(Player player, PlayerInventory inventory, Location at, ItemStack item, int remainder) {
            if (inserted == 0 && remainder == item.getAmount()) return false;
            int unpaid = remainder;
            try {
                ItemStack[] live = inventory.getStorageContents();
                boolean matches = inserted == item.getAmount() - remainder;
                for (int i = 0; matches && i < after.length; i++) {
                    if (after[i] == 0) continue;
                    matches = i < live.length && live[i] != null && live[i].getAmount() == after[i]
                            && item.isSimilar(live[i]);
                }
                if (matches) {
                    for (int i = 0; i < after.length; i++) {
                        if (after[i] == 0) continue;
                        ItemStack original = before[i] == 0 ? null : item.clone();
                        if (original != null) original.setAmount(before[i]);
                        inventory.setItem(i, original);
                        unpaid += after[i] - before[i];
                    }
                    return false;
                }
            } catch (RuntimeException | LinkageError failure) {
                Bukkit.getLogger().warning("Could not undo item delivery for " + player.getUniqueId() + ": " + failure);
            }
            StationDropRecovery.archiveDelivery(PluginAccess.pluginOrNull(), at == null ? player.getLocation() : at,
                    player.getUniqueId(), item, unpaid);
            return true;
        }
    }

    /** Records an outstanding stack for manual reconciliation. A station may have no player. */
    public static void archive(Location at, java.util.UUID player, ItemStack item) {
        if (item == null || item.isEmpty()) return;
        StationDropRecovery.archiveDelivery(PluginAccess.pluginOrNull(), at, player, item, item.getAmount());
    }

    /** False permits refund. An uncertain drop is archived and returns true to prevent replay. */
    public static boolean tryDrop(World world, Location at, ItemStack item) {
        if (world == null || at == null || item == null || item.isEmpty()) {
            return false;
        }
        var outcome = spawn(world, at, item.clone(), null);
        if (outcome == Outcome.UNKNOWN) archive(at, null, item);
        return outcome != Outcome.REFUSED;
    }

    private static void give(Player player, ItemStack item, Consumer<ItemStack> overflow) {
        if (player == null || item == null) {
            return;
        }
        for (ItemStack leftover : player.getInventory().addItem(item).values()) {
            if (leftover != null && !leftover.isEmpty()) {
                overflow.accept(leftover);
            }
        }
    }

    /**
     * Drops one overflow stack and reports whether it actually entered the world.
     *
     * Paper returns an entity wrapper even when another plugin cancels ItemSpawnEvent, so the return value of
     * dropItemNaturally alone does not prove delivery.
     */
    static boolean dropVerified(World world, Location at, ItemStack item) {
        if (world == null || at == null || item == null || item.isEmpty()) {
            return false;
        }
        return spawn(world, at, item, null, true) == Outcome.ACCEPTED;
    }

    private static void deliverOrWarn(Player player, Location at, ItemStack leftover) {
        boolean delivered;
        try {
            delivered = dropVerified(at == null ? null : at.getWorld(), at, leftover);
        } catch (RuntimeException | LinkageError failure) {
            delivered = false;
            Bukkit.getLogger().warning(FarmersDelightApi.consoleMessage("plugin.item_delivery_failed",
                    "player", player.getName(), "pos", String.valueOf(at), "error", String.valueOf(failure)));
        }
        if (!delivered) archive(at, player.getUniqueId(), leftover);
        if (!delivered && REJECTED_DROPS.allow("item-delivery", player.getUniqueId().toString())) {
            Bukkit.getLogger().warning(FarmersDelightApi.consoleMessage("plugin.item_delivery_refused",
                    "player", player.getName(), "pos", String.valueOf(at),
                    "item", leftover.getAmount() + "x " + leftover.getType()));
        }
    }
}
