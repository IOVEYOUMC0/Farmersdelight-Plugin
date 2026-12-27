package com.huidu.farmersdelight.command;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.buff.CustomBuff;
import com.huidu.farmersdelight.api.buff.CustomBuffRegistry;
import com.huidu.farmersdelight.api.text.FarmersDelightText;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.manager.BuffBossbarManager;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Function;

import static com.huidu.farmersdelight.command.CommandSupport.button;
import static com.huidu.farmersdelight.command.CommandSupport.isInteger;
import static com.huidu.farmersdelight.command.CommandSupport.message;
import static com.huidu.farmersdelight.command.CommandSupport.normalize;
import static com.huidu.farmersdelight.command.CommandSupport.onlinePlayerNames;
import static com.huidu.farmersdelight.command.CommandSupport.page;
import static com.huidu.farmersdelight.command.CommandSupport.parsePositiveInt;
import static com.huidu.farmersdelight.command.CommandSupport.prefixFilter;
import static com.huidu.farmersdelight.command.CommandSupport.send;
import static com.huidu.farmersdelight.command.CommandSupport.sendPage;

final class BuffSubCommand extends SubCommand {
    private static final List<String> LEVELS = List.of("", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X");
    private final FarmersDelightPlugin plugin;

    BuffSubCommand(FarmersDelightPlugin plugin) {
        super("buff", List.of("effect"), "farmersdelight.admin", "command.help_buff", () -> plugin.isBuffSystemEnabled());
        this.plugin = plugin;
    }

    // /fd buff give <player> <buffId> <time> <level>  — grant a registered custom buff (fixed order)
    // /fd buff clear <player> [buffId]                — remove one buff, or all when omitted
    @Override
    void execute(CommandSender sender, String label, String[] args) {
        if (args.length < 2) {
            sendBuffUsage(sender);
            return;
        }
        switch (normalize(args[1])) {
            case "give", "add", "grant" -> executeBuffGive(sender, args);
            case "clear", "remove" -> executeBuffClear(sender, args);
            case "list" -> listBuffs(sender, page(sender, args, 2));
            default -> sendBuffUsage(sender);
        }
    }

    private void executeBuffGive(CommandSender sender, String[] args) {
        if (args.length < 4 || args.length > 6) {
            sendBuffUsage(sender);
            return;
        }
        int seconds = args.length > 4 ? positive(args[4]) : 30;
        int level = args.length > 5 ? positive(args[5]) : 1;
        if (seconds == 0 || seconds > Integer.MAX_VALUE / 20 || level == 0) {
            send(sender, message(sender, "command.buff_invalid_numbers", Map.of("max", Integer.MAX_VALUE / 20)));
            return;
        }
        List<Player> targets = resolveTargets(sender, args[2]);
        if (targets.isEmpty()) return;
        CustomBuff buff = resolveBuff(args[3]);
        if (buff == null) {
            unknown(sender, args[3]);
            return;
        }
        dispatch(sender, targets, args[2], target -> BuffCommandBatch.grant(target, buff, level, seconds),
                (name, result) -> given(sender, name, buff, level, seconds, result));
    }

    private static int positive(String token) {
        return isInteger(token) ? parsePositiveInt(token, 0) : 0;
    }

    static Component given(CommandSender sender, String name, CustomBuff buff, int level, int seconds,
                           BuffCommandBatch result) {
        Component effect = display(sender, buff);
        if (result.failed() == 1 && result.skipped() + result.succeeded() == 0) {
            return message(sender, "command.buff_not_grantable", Map.of("buff", effect));
        }
        if (result.skipped() == 1 && result.failed() + result.succeeded() == 0) {
            return message(sender, "command.buff_unchanged", Map.of("player", name));
        }
        String key = result.succeeded() + result.failed() + result.skipped() > 1
                ? "command.buff_given_batch" : "command.buff_given";
        return message(sender, key, Map.of("player", name, "buff", effect,
                "level", level < LEVELS.size() ? LEVELS.get(level) : String.valueOf(level),
                "duration", FarmersDelightText.formatDuration(seconds), "seconds", seconds,
                "success", result.succeeded(), "failed", result.failed(), "skipped", result.skipped()));
    }

    private void executeBuffClear(CommandSender sender, String[] args) {
        if (args.length < 3 || args.length > 4) {
            sendBuffUsage(sender);
            return;
        }
        List<Player> targets = resolveTargets(sender, args[2]);
        if (targets.isEmpty()) return;
        CustomBuff one = args.length == 4 ? resolveBuff(args[3]) : null;
        if (args.length == 4 && one == null) {
            unknown(sender, args[3]);
            return;
        }
        dispatch(sender, targets, args[2], target -> BuffCommandBatch.clear(target, one), (name, result) -> {
            if (targets.size() > 1 || result.failed() > 0) {
                return message(sender, "command.buff_cleared_batch", Map.of(
                        "count", result.effects(), "success", result.succeeded(),
                        "failed", result.failed(), "skipped", result.skipped()));
            }
            if (result.skipped() > 0) {
                return message(sender, "command.buff_unchanged", Map.of("player", name));
            }
            return one == null
                    ? message(sender, "command.buff_cleared_all", Map.of("player", name, "count", result.effects()))
                    : message(sender, "command.buff_cleared_one", Map.of(
                            "player", name, "count", result.effects(), "buff", display(sender, one)));
        });
    }

    private void dispatch(CommandSender sender, List<Player> targets, String selector,
                          Function<Player, BuffCommandBatch> action,
                          BiFunction<String, BuffCommandBatch, Component> receipt) {
        AtomicReference<String> name = new AtomicReference<>(selector);
        BuffCommandBatch.dispatch(plugin.scheduler(), targets, target -> {
            if (targets.size() == 1) name.set(target.getName());
            return action.apply(target);
        }, result -> {
            Runnable report = () -> send(sender, receipt.apply(name.get(), result));
            if (sender instanceof Entity entity) plugin.scheduler().runForEntity(entity, report);
            else plugin.scheduler().run(report);
        });
    }

    static Component display(CommandSender sender, CustomBuff buff) {
        String locale = sender instanceof Player player ? I18n.getPlayerLocale(player) : I18n.getDefaultLocale();
        String name = BuffBossbarManager.localizedName(buff, locale);
        if (!(sender instanceof Player player)) {
            return Component.text(name.equals(buff.id()) ? name : name + " (" + buff.id() + ")");
        }
        Component tooltip = Component.text(buff.id());
        if (player.hasResourcePack()) {
            BuffBossbarManager manager = BuffBossbarManager.active();
            if (manager != null) {
                var settings = manager.displaySettings(buff);
                if (settings.visible() && !settings.icon().isBlank()) {
                    Component icon = FarmersDelightText.glyph(settings.icon());
                    if (!Component.empty().equals(icon)) tooltip = icon.appendSpace().append(tooltip);
                }
            }
        }
        return Component.text(name).hoverEvent(tooltip);
    }

    private void listBuffs(CommandSender sender, int page) {
        List<CustomBuff> buffs = List.copyOf(CustomBuffRegistry.all());
        send(sender, message(sender, "command.buff_list", Map.of("count", buffs.size())));
        sendPage(sender, buffs, page, "/fd buff list ", buff -> {
            Component line = message(sender, "command.buff_entry", Map.of("buff", display(sender, buff)));
            if (sender instanceof Player && buff.id().matches("[a-z0-9._-]+:[a-z0-9._/-]+")) {
                line = line.clickEvent(ClickEvent.suggestCommand("/fd buff give @s " + buff.id() + " "));
            }
            return line;
        });
    }

    private void unknown(CommandSender sender, String token) {
        send(sender, message(sender, "command.buff_unknown", Map.of(
                "buff", token, "buffs", button(sender, "command.buff_available", "/fd buff list", false))));
    }

    // Resolves a player argument to one or more targets. Supports the @a / @p / @s selectors plus a
    // literal player name. Returns an empty list (after messaging the sender) when nothing matched.
    private List<Player> resolveTargets(CommandSender sender, String token) {
        String selector = normalize(token);
        switch (selector) {
            case "@a" -> {
                List<Player> players = new ArrayList<>(Bukkit.getOnlinePlayers());
                if (players.isEmpty()) send(sender, message(sender, "command.buff_no_targets"));
                return players;
            }
            case "@p", "@s" -> {
                if (sender instanceof Player self) {
                    return List.of(self);
                }
                send(sender, message(sender, "command.player_only"));
                return List.of();
            }
            default -> {
                Player player = Bukkit.getPlayerExact(token);
                if (player == null) {
                    send(sender, message(sender, "command.buff_player_not_found",
                            Map.of("player", token)));
                    return List.of();
                }
                return List.of(player);
            }
        }
    }

    private CustomBuff resolveBuff(String token) {
        if (token == null) {
            return null;
        }
        String normalized = normalize(token);
        CustomBuff exact = CustomBuffRegistry.byId(normalized);
        if (exact != null) {
            return exact;
        }
        CustomBuff shortMatch = null;
        for (CustomBuff buff : CustomBuffRegistry.all()) {
            if (buff.id().equalsIgnoreCase(normalized)) {
                return buff;
            }
            if (shortId(buff.id()).equalsIgnoreCase(normalized)) {
                if (shortMatch != null) {
                    return null;
                }
                shortMatch = buff;
            }
        }
        return shortMatch;
    }

    private static String shortId(String id) {
        int colon = id.indexOf(':');
        return colon >= 0 ? id.substring(colon + 1) : id;
    }

    private void sendBuffUsage(CommandSender sender) {
        send(sender, message(sender, "command.buff_usage"));
        if (sender instanceof Player) {
            send(sender, button(sender, "command.buff_give", "/fd buff give ", true).appendSpace()
                    .append(button(sender, "command.buff_clear", "/fd buff clear ", true)).appendSpace()
                    .append(button(sender, "command.buff_available", "/fd buff list", false)));
        }
    }

    @Override
    List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length == 2) {
            return prefixFilter(normalize(args[1]), List.of("give", "clear", "list"));
        }
        String mode = normalize(args[1]);
        if (mode.equals("give") || mode.equals("add") || mode.equals("grant")) {
            switch (args.length) {
                case 3 -> {
                    // Player slot — selectors + names only.
                    return prefixFilter(normalize(args[2]), targetOptions());
                }
                case 4 -> {
                    // Buff slot.
                    return prefixFilter(normalize(args[3]), buffSuffixes());
                }
                // args.length >= 5 — time/level slots, intentionally no completion.
                default -> {
                    return List.of();
                }
            }
        } else if (mode.equals("clear") || mode.equals("remove")) {
            switch (args.length) {
                case 3 -> {
                    // Player slot (required) — selectors + names only, never the buff list.
                    return prefixFilter(normalize(args[2]), targetOptions());
                }
                case 4 -> {
                    // Optional buff slot — buff ids only.
                    return prefixFilter(normalize(args[3]), buffSuffixes());
                }
                default -> {
                    return List.of();
                }
            }
        }
        return List.of();
    }

    // Slot placeholder sources kept distinct so tab completion never leaks one argument range into
    // another: targetOptions() is only used for the player position, buffSuffixes() for the buff one.
    private List<String> targetOptions() {
        List<String> options = new ArrayList<>(List.of("@a", "@p", "@s"));
        options.addAll(onlinePlayerNames());
        return options;
    }

    private List<String> buffSuffixes() {
        TreeSet<String> ids = new TreeSet<>(Comparator.comparing((String value) -> value.toLowerCase(Locale.ROOT))
                .thenComparing(Comparator.naturalOrder()));
        for (CustomBuff buff : CustomBuffRegistry.all()) {
            ids.add(buff.id());
        }
        return new ArrayList<>(ids);
    }
}
