package com.huidu.farmersdelight.command;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.i18n.I18n;
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.util.Map;

import static com.huidu.farmersdelight.command.CommandSupport.message;
import static com.huidu.farmersdelight.command.CommandSupport.send;

/** Snapshot the pass before releasing the guard. Resolve the sender's locale on their own thread. */
final class ReloadCommandReporter {

    private ReloadCommandReporter() {
    }

    static void success(FarmersDelightPlugin plugin, CommandSender sender) {
        long total = plugin.reloadTotalMillis();
        int issues = plugin.reloadIssueCount();
        long[] phases = plugin.reloadPhaseNanos();
        String progress = plugin.recipeRegistrations().progress();
        reply(plugin, sender, () -> send(sender, receipt(sender, total, issues, phases, progress)));
    }

    static Component receipt(CommandSender sender, long total, int issues, long[] phases, String progress) {
        String locale = sender instanceof Player player ? I18n.getPlayerLocale(player) : I18n.getDefaultLocale();
        String split = ReloadTiming.composeSegments(total, phases, name -> I18n.get("command.reload_phase_" + name, locale));
        Component details = Component.text(split);
        if (!progress.isEmpty()) {
            if (!split.isEmpty()) details = details.append(Component.newline());
            details = details.append(message(sender, "command.reload_registered", Map.of("progress", progress)));
        }
        Component extra = Component.empty();
        if (!split.isEmpty() || !progress.isEmpty()) {
            extra = sender instanceof Player
                    ? Component.space().append(message(sender, "command.reload_details").hoverEvent(details))
                    : Component.newline().append(details);
        }
        return message(sender, issues > 0 ? "command.reload_report_issues" : "command.reload_report",
                Map.of("total", total, "issues", issues, "split", extra));
    }

    static void refused(FarmersDelightPlugin plugin, CommandSender sender, Integer seconds) {
        reply(plugin, sender, () -> send(sender, seconds == null
                ? message(sender, "command.reload_busy")
                : message(sender, "command.reload_cooldown", Map.of("seconds", seconds))));
    }

    static void failure(FarmersDelightPlugin plugin, CommandSender sender, String error) {
        I18n.logWarning("plugin.reload_failed", "error", error == null
                ? I18n.get("command.reload_publication_failed") : error.replace('\n', ' ').replace('\r', ' '));
        reply(plugin, sender, () -> send(sender, message(sender, "command.reload_failed", Map.of("error",
                message(sender, error == null ? "command.reload_publication_failed" : "command.reload_check_console")))));
    }

    private static void reply(FarmersDelightPlugin plugin, CommandSender sender, Runnable report) {
        if (sender instanceof Entity entity) {
            plugin.scheduler().runForEntity(entity, report);
        } else {
            report.run();
        }
    }
}
