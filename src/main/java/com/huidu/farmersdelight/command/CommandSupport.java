package com.huidu.farmersdelight.command;

import com.huidu.farmersdelight.i18n.I18n;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;

final class CommandSupport {

    static final String BASE_PERMISSION = "farmersdelight.command";
    static final String ADMIN_PERMISSION = "farmersdelight.admin";
    static final String DISCOVERY_PERMISSION = "farmersdelight.command.recipe.discovery";
    private static final Pattern ARGUMENT = Pattern.compile("\\{([a-zA-Z0-9_-]+)}");
    private static final int PAGE_SIZE = 7;

    private CommandSupport() {
    }

    static String normalize(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    static List<String> prefixFilter(String partial, List<String> options) {
        List<String> completions = new ArrayList<>();
        for (String option : options) {
            if (option.toLowerCase(Locale.ROOT).startsWith(partial)) {
                completions.add(option);
            }
        }
        return completions;
    }

    static List<String> onlinePlayerNames() {
        List<String> names = new ArrayList<>();
        for (Player online : Bukkit.getOnlinePlayers()) {
            names.add(online.getName());
        }
        return names;
    }

    static boolean isInteger(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isDigit(value.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    static int parsePositiveInt(String value, int fallback) {
        try {
            int parsed = Integer.parseInt(value);
            return parsed > 0 ? parsed : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    static Component message(CommandSender sender, String key) {
        return I18n.getComponent(key, sender instanceof Player player ? player : null);
    }

    static Component message(CommandSender sender, String key, Map<String, ?> arguments) {
        return fill(message(sender, key), arguments);
    }

    // Resolve values once, after the trusted language template has been parsed.
    static Component fill(Component template, Map<String, ?> arguments) {
        return template.replaceText(config -> config.match(ARGUMENT).replacement((match, builder) -> {
            Object value = arguments.get(match.group(1));
            if (value == null) return builder;
            return value instanceof Component component ? component : Component.text(value.toString());
        }));
    }

    static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    static void send(CommandSender sender, Component message) {
        if (sender instanceof Player) sender.sendMessage(message);
        else sender.sendMessage(plain(message));
    }

    static boolean canReceiveAdminReport(CommandSender sender) {
        return (!(sender instanceof Player player) || player.isOnline())
                && sender.hasPermission(BASE_PERMISSION) && sender.hasPermission(ADMIN_PERMISSION);
    }

    static Component button(CommandSender sender, String key, String command, boolean suggest) {
        if (!(sender instanceof Player)) return Component.text(command);
        return Component.empty().append(action(sender, key).hoverEvent(Component.text(command))
                .clickEvent(suggest ? ClickEvent.suggestCommand(command) : ClickEvent.runCommand(command)));
    }

    static Component action(CommandSender sender, String key) {
        return message(sender, "command.action", Map.of("label", message(sender, key)));
    }

    static void sendPage(CommandSender sender, List<Component> lines, int page, String pagePrefix) {
        sendPage(sender, lines, page, pagePrefix, Function.identity());
    }

    static <T> void sendPage(CommandSender sender, List<T> lines, int page, String pagePrefix,
                             Function<T, Component> render) {
        if (page == 0 && !(sender instanceof Player)) {
            lines.forEach(line -> send(sender, render.apply(line)));
            return;
        }
        int pages = Math.max(1, Math.ceilDiv(lines.size(), PAGE_SIZE));
        if (page < 1 || page > pages) {
            send(sender, message(sender, "command.invalid_page", Map.of("pages", pages)));
            return;
        }
        int start = (page - 1) * PAGE_SIZE;
        lines.subList(start, Math.min(start + PAGE_SIZE, lines.size())).forEach(line -> send(sender, render.apply(line)));
        if (pages == 1) return;
        Component nav = message(sender, "command.page", Map.of("page", page, "pages", pages));
        if (pagePrefix != null && page > 1) nav = nav.appendSpace().append(button(sender, "command.previous", pagePrefix + (page - 1), false));
        if (pagePrefix != null && page < pages) nav = nav.appendSpace().append(button(sender, "command.next", pagePrefix + (page + 1), false));
        send(sender, nav);
    }

    static int page(CommandSender sender, String[] args, int index) {
        if (args.length == index) return sender instanceof Player ? 1 : 0;
        if (args.length != index + 1 || !isInteger(args[index])) return -1;
        return parsePositiveInt(args[index], -1);
    }

    static void sendNoPermission(CommandSender sender) {
        send(sender, message(sender, "general.no_permission"));
    }
}
