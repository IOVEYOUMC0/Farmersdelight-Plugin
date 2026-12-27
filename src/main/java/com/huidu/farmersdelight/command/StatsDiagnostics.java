package com.huidu.farmersdelight.command;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.FarmersDelightApi;
import com.huidu.farmersdelight.recipe.RecipeDiscoveryManager.StorageStatus;
import com.huidu.farmersdelight.util.scheduler.AsyncSnapshot;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.huidu.farmersdelight.command.CommandSupport.*;

final class StatsDiagnostics {
    static final String PATH = "/fd stats doctor";

    private StatsDiagnostics() {}

    static void run(FarmersDelightPlugin plugin, CommandSender sender) {
        send(sender, message(sender, "command.doctor_platform", Map.of(
                "fd", plugin.getPluginMeta().getVersion(), "api", FarmersDelightApi.get().apiVersion(),
                "server", plugin.getServer().getName(), "mc", plugin.getServer().getMinecraftVersion(),
                "ce", java.util.Objects.toString(plugin.resolveCraftEngineVersion(), "?"))));
        show(sender, plugin.getCookingPotRecipes().getRecipeCount(), plugin.getCuttingBoardRecipes().getRecipeCount(),
                plugin.getRecipeDiscoveryManager().storageStatus(), plugin.scheduler().asyncSnapshot(),
                plugin.isDatapackRestartPending(), AddonReport.collect(plugin));
        Path directory = plugin.getDataFolder().toPath().resolve("station-drop-recovery");
        if (!plugin.scheduler().tryRunAsync(() -> {
            String count = recoveryCount(directory);
            if (!plugin.isEnabled()) return;
            Runnable reply = () -> {
                if (canReceiveAdminReport(sender)) finish(sender, count);
            };
            if (sender instanceof Entity entity) plugin.scheduler().runForEntity(entity, reply);
            else plugin.scheduler().run(reply);
        })) finish(sender, "?");
    }

    static void finish(CommandSender sender, String count) {
        send(sender, message(sender, "command.doctor_recovery", Map.of("count", count)));
        if (sender instanceof Player) {
            send(sender, button(sender, "command.open_stats", "/fd stats", false)
                    .appendSpace().append(button(sender, "command.refresh", PATH, false)));
        }
    }

    static String recoveryCount(Path directory) {
        int count = 0;
        int scanned = 0;
        try (var entries = Files.newDirectoryStream(directory)) {
            for (Path file : entries) {
                if (++scanned > 256) return count + "+";
                String name = file.getFileName().toString();
                if ((name.endsWith(".items") || name.endsWith(".pot.nbt")) && Files.isRegularFile(file)) count++;
            }
            return Integer.toString(count);
        } catch (NoSuchFileException absent) {
            return "0";
        } catch (IOException | DirectoryIteratorException unavailable) {
            return "?";
        }
    }

    static void show(CommandSender sender, int pot, int board, StorageStatus storage, AsyncSnapshot pool,
                     boolean restart, List<AddonReport> addons) {
        send(sender, message(sender, "command.doctor_recipes", Map.of("pot", pot, "board", board)));
        String state = storage.failed() ? "failed" : storage.ready() ? "ready" : "idle";
        send(sender, message(sender, "command.doctor_storage", Map.of(
                "enabled", message(sender, storage.enabled() ? "command.doctor_on" : "command.doctor_off"),
                "state", message(sender, "command.doctor_" + state),
                "pending", storage.pending(), "dirty", storage.dirty())));
        send(sender, message(sender, "command.doctor_pool", Map.of("queued", pool.queueDepth(),
                "inflight", pool.inFlight(), "rejected", pool.rejected())));
        if (pool.rejected() > 0) send(sender, message(sender, "command.doctor_rejections"));
        long declared = addons.stream().filter(a -> a.state() == AddonReport.State.REGISTERED
                && a.compatibility() == AddonReport.Compatibility.COMPATIBLE).count();
        send(sender, message(sender, "command.doctor_addons", Map.of("count", declared, "total", addons.size())));
        if (restart) send(sender, message(sender, "command.doctor_restart"));
    }
}
