package com.huidu.farmersdelight.storage;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.util.ItemDelivery;
import net.momirealms.craftengine.libraries.nbt.CompoundTag;
import net.momirealms.craftengine.libraries.nbt.Tag;
import org.bukkit.Location;
import org.bukkit.inventory.ItemStack;

import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.UUID;
import java.util.logging.Level;
import java.util.zip.GZIPOutputStream;

public final class StationDropRecovery {
    private static final String ITEMS = ".items";
    private static final String POT = ".pot.nbt";
    private static final String BOARD = ".board.nbt";

    private StationDropRecovery() {
    }

    public static boolean isPendingArchive(String name) {
        return name.endsWith(ITEMS) || name.endsWith(POT) || name.endsWith(BOARD);
    }

    public static void deliver(FarmersDelightPlugin plugin, Location location, List<ItemStack> items) {
        if (items.isEmpty()) return;
        List<ItemStack> snapshot = items.stream().map(ItemStack::clone).toList();
        Path record;
        try {
            record = write(plugin, location, ITEMS, ItemStack.serializeItemsAsBytes(snapshot));
        } catch (IOException | RuntimeException | LinkageError failure) {
            plugin.getLogger().log(Level.SEVERE, "Could not archive station drops at " + location, failure);
            for (ItemStack item : snapshot) ItemDelivery.tryDrop(location.getWorld(), location, item);
            return;
        }
        plugin.scheduler().tryRunLaterAt(location, () -> {
            if (!location.getWorld().isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4)) return;
            for (ItemStack item : snapshot) {
                if (!ItemDelivery.tryDrop(location.getWorld(), location, item)) {
                    plugin.getLogger().warning("Station drop refused at " + location + ". Inspect " + record);
                    return;
                }
            }
            try {
                Files.move(record, record.resolveSibling(record.getFileName() + ".spawned"));
            } catch (IOException failure) {
                plugin.getLogger().log(Level.WARNING, "Could not label station drops as spawned at " + location,
                        failure);
            }
        }, 1L, () -> plugin.getLogger().warning("Deferred station drops remain in " + record));
    }

    public static void archiveDelivery(FarmersDelightPlugin plugin, Location at, UUID player, ItemStack item, int amount) {
        String message = "Check delivery to " + player + " at " + at + ", outstanding " + amount + "x " + item.getType();
        if (plugin == null || amount <= 0) {
            org.bukkit.Bukkit.getLogger().severe(message);
            return;
        }
        try {
            ItemStack unpaid = item.clone();
            unpaid.setAmount(amount);
            Path record = write(plugin, at, "_" + player + ITEMS, ItemStack.serializeItemsAsBytes(List.of(unpaid)));
            plugin.getLogger().warning(message + ". Inspect " + record);
        } catch (IOException | RuntimeException | LinkageError failure) {
            plugin.getLogger().log(Level.SEVERE, message + ". Could not archive delivery", failure);
        }
    }

    public static void archivePot(FarmersDelightPlugin plugin, Location location, CompoundTag data) {
        archiveNbt(plugin, location, data, POT, "cooking pot");
    }

    public static void archiveBoard(FarmersDelightPlugin plugin, Location location, CompoundTag data) {
        archiveNbt(plugin, location, data, BOARD, "cutting board");
    }

    private static void archiveNbt(FarmersDelightPlugin plugin, Location location, CompoundTag data,
                                   String extension, String station) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (var output = new DataOutputStream(new GZIPOutputStream(bytes))) {
                output.writeByte(Tag.TAG_COMPOUND_ID);
                output.writeUTF("");
                data.write(output);
            }
            Path record = write(plugin, location, extension, bytes.toByteArray());
            plugin.getLogger().warning("Removed " + station + " contents were archived at " + record);
        } catch (IOException | RuntimeException | LinkageError failure) {
            plugin.getLogger().log(Level.SEVERE, "Could not archive removed " + station + " at " + location, failure);
        }
    }

    private static Path write(FarmersDelightPlugin plugin, Location location, String extension, byte[] payload)
            throws IOException {
        Path directory = plugin.getDataFolder().toPath().resolve("station-drop-recovery");
        Files.createDirectories(directory);
        String name = location.getWorld().getUID() + "_" + location.getBlockX() + "_"
                + location.getBlockY() + "_" + location.getBlockZ() + "_" + UUID.randomUUID();
        Path temporary = directory.resolve(name + ".tmp");
        Path record = directory.resolve(name + extension);
        try {
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE)) {
                ByteBuffer bytes = ByteBuffer.wrap(payload);
                while (bytes.hasRemaining()) channel.write(bytes);
                channel.force(true);
            }
            return Files.move(temporary, record, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
