package com.huidu.farmersdelight.command;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.i18n.I18n;
import org.bukkit.command.CommandSender;

import java.util.HashMap;
import java.util.Map;

/** Formats the command-facing result of a reload pass. */
final class ReloadCommandReporter {

    private static final String PHASE_SEPARATOR = ": ";

    private ReloadCommandReporter() {
    }

    static void success(FarmersDelightPlugin plugin, CommandSender sender) {
        sender.sendMessage(I18n.getComponent("general.config_reloaded", placeholders()));
        Map<String, String> report = placeholders();
        long totalMillis = plugin.reloadTotalMillis();
        report.put("total", String.valueOf(totalMillis));
        String phases = ReloadTiming.composeSegments(totalMillis, plugin.reloadPhaseNanos());
        String progress = plugin.recipeRegistrations().progress();
        report.put("split", ReloadTiming.split(phases, PHASE_SEPARATOR)
                + (progress.isEmpty() ? "" : (phases.isEmpty() ? "" : " ") + "registered " + progress));
        sender.sendMessage(I18n.getComponent("command.reload_report", report));
        int issues = plugin.reloadIssueCount();
        if (issues > 0) {
            sender.sendMessage(I18n.getComponent("command.reload_report_issues",
                    Map.of("prefix", report.get("prefix"), "issues", String.valueOf(issues))));
        }
    }

    static void failure(CommandSender sender, String message) {
        I18n.logWarning("plugin.reload_failed", "error", message);
        Map<String, String> report = placeholders();
        report.put("error", message);
        sender.sendMessage(I18n.getComponent("command.reload_failed", report));
    }

    private static Map<String, String> placeholders() {
        Map<String, String> values = new HashMap<>();
        values.put("prefix", I18n.get("general.prefix"));
        return values;
    }
}
