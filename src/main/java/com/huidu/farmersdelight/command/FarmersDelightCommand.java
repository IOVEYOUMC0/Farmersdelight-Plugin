package com.huidu.farmersdelight.command;

import com.huidu.farmersdelight.BuildFlags;
import com.huidu.farmersdelight.FarmersDelightPlugin;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.entity.Player;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.huidu.farmersdelight.command.CommandSupport.BASE_PERMISSION;
import static com.huidu.farmersdelight.command.CommandSupport.message;
import static com.huidu.farmersdelight.command.CommandSupport.send;
import static com.huidu.farmersdelight.command.CommandSupport.normalize;
import static com.huidu.farmersdelight.command.CommandSupport.sendNoPermission;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class FarmersDelightCommand implements CommandExecutor, TabCompleter {

    private final Map<String, SubCommand> commands = new LinkedHashMap<>();
    private final List<SubCommand> commandList = new ArrayList<>();

    public FarmersDelightCommand(FarmersDelightPlugin plugin) {
        registerCommands(plugin);
    }

    FarmersDelightCommand(SubCommand... commands) {
        for (SubCommand command : commands) {
            register(command);
        }
    }

    private void registerCommands(FarmersDelightPlugin plugin) {
        register(new RecipeSubCommand(plugin));
        register(new GameplayCommand(plugin, "info", () -> plugin.foodInformation().informationEnabled() || plugin.inspection().stationsEnabled()));
        register(new GameplayCommand(plugin, "collection", plugin.foodInformation()::collectionEnabled));
        register(new GameplayCommand(plugin, "effects", plugin.foodInformation()::effectsEnabled));
        register(new GameplayCommand(plugin, "track", plugin.recipePlanning()::trackingEnabled));
        register(new ReloadSubCommand(plugin));
        register(new CleanupSubCommand(plugin));
        register(new BuffSubCommand(plugin));
        register(new StatsSubCommand(plugin));
        register(new VersionSubCommand(plugin));
        register(new SubCommand("help", List.of("?"), null, "command.help_help") {
            @Override
            void execute(CommandSender sender, String label, String[] args) {
                sendHelp(sender, label);
            }

            @Override
            List<String> tabComplete(CommandSender sender, String[] args) {
                return List.of();
            }
        });
        if (BuildFlags.DEBUG_TOOLS) {
            DebugToolsSubCommand debugTools = DebugToolsSubCommand.create(plugin);
            if (debugTools != null) {
                register(debugTools);
            }
        }
    }

    private void register(SubCommand command) {
        commandList.add(command);
        commands.put(command.name(), command);
        for (String alias : command.aliases()) {
            commands.put(normalize(alias), command);
        }
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @Nullable Command command, @NotNull String label, @NotNull String[] args) {
        if (!sender.hasPermission(BASE_PERMISSION)) {
            sendNoPermission(sender);
            return true;
        }

        if (args.length == 0) {
            sendHelp(sender, label);
            return true;
        }

        SubCommand subCommand = commands.get(normalize(args[0]));
        if (subCommand == null) {
            sendHelp(sender, label);
            return true;
        }

        if (!subCommand.canUse(sender)) {
            // A subcommand whose feature is switched off is refused as unknown rather than as a permission
            // problem: the sender may well hold the permission, the feature just is not running.
            if (!subCommand.isAvailable()) {
                sendHelp(sender, label);
            } else {
                sendNoPermission(sender);
            }
            return true;
        }

        subCommand.execute(sender, label, args);
        return true;
    }

    @Override
    public @NotNull List<String> onTabComplete(@NotNull CommandSender sender, @Nullable Command command, @NotNull String alias, @NotNull String[] args) {
        if (!sender.hasPermission(BASE_PERMISSION)) {
            return List.of();
        }

        if (args.length <= 1) {
            String partial = args.length == 0 ? "" : normalize(args[0]);
            List<String> completions = new ArrayList<>();
            for (SubCommand subCommand : commandList) {
                if (subCommand.canUse(sender) && subCommand.name().startsWith(partial)) {
                    completions.add(subCommand.name());
                }
            }
            return completions;
        }

        SubCommand subCommand = commands.get(normalize(args[0]));
        if (subCommand == null || !subCommand.canUse(sender)) {
            return List.of();
        }
        return subCommand.tabComplete(sender, args);
    }

    private void sendHelp(CommandSender sender, String label) {
        send(sender, message(sender, "command.help_title"));
        String root = "/fd ";
        group(sender, root, "command.help_play", "recipe", "info", "collection", "effects", "track", "version", "help");
        group(sender, root, "command.help_manage", "buff", "stats");
        group(sender, root, "command.help_maintain", "reload", "cleanup", "debugtools");
    }

    private void group(CommandSender sender, String root, String heading, String... names) {
        boolean started = false;
        for (String name : names) {
            SubCommand command = commands.get(name);
            if (command == null || !command.canUse(sender)) continue;
            if (!started) send(sender, message(sender, heading));
            started = true;
            String path = root + name;
            Component summary = message(sender, "command.help_line",
                    Map.of("path", path, "description", message(sender, command.helpKey())));
            Component details = name.equals("recipe") ? RecipeSubCommand.helpUsage(sender)
                    : message(sender, "command.help_" + name + "_usage");
            if (name.equals("recipe") && (sender.hasPermission(CommandSupport.ADMIN_PERMISSION)
                    || sender.hasPermission(CommandSupport.DISCOVERY_PERMISSION))) {
                details = details.appendNewline().append(message(sender, "command.help_discovery_usage"))
                        .appendNewline().append(message(sender, "command.help_permission",
                                Map.of("permission", CommandSupport.DISCOVERY_PERMISSION + " / " + CommandSupport.ADMIN_PERMISSION)));
            }
            if (!command.aliases().isEmpty()) {
                details = details.appendNewline().append(message(sender, "command.help_alias",
                        Map.of("aliases", String.join(", ", command.aliases()))));
            }
            details = details.appendNewline().append(message(sender, "command.help_permission",
                    Map.of("permission", command.permission())));
            if (sender instanceof Player) {
                ClickEvent click = switch (name) {
                    case "version", "stats", "help", "recipe", "collection", "effects", "info", "track" -> ClickEvent.runCommand(path);
                    default -> ClickEvent.suggestCommand(path + " ");
                };
                send(sender, summary.hoverEvent(message(sender, command.helpKey()).appendNewline().append(details)).clickEvent(click));
            } else {
                send(sender, summary);
                send(sender, details);
            }
        }
    }
}
