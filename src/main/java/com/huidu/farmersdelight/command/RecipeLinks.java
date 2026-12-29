package com.huidu.farmersdelight.command;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.recipe.JumpTarget;
import com.huidu.farmersdelight.api.util.PerformanceProbe;
import com.huidu.farmersdelight.config.RecipeModules;
import com.huidu.farmersdelight.gui.RecipeAccess;
import com.huidu.farmersdelight.gui.RecipeBookmarks;
import com.huidu.farmersdelight.recipe.RecipeDiscoveryManager;
import com.huidu.farmersdelight.util.ItemUtils;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.TranslationArgument;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.huidu.farmersdelight.command.CommandSupport.*;
import static com.huidu.farmersdelight.gui.RecipeAccess.supportsType;

/** Command and GUI actions share the same access checks, including on the receiving region. */
public final class RecipeLinks {
    static final List<String> ACTIONS = List.of("view", "share", "plan", "effect", "save");
    static final List<String> AMOUNTS = List.of("1", "8", "16", "32", "64");
    private static final NamespacedKey MUTED = NamespacedKey.fromString("farmersdelight:mute_recipes");
    private final FarmersDelightPlugin plugin;
    private final Cooldown outgoing = new Cooldown();
    private final Cooldown incoming = new Cooldown();

    public RecipeLinks(FarmersDelightPlugin plugin) {
        this.plugin = plugin;
    }

    public void reset() {
        outgoing.clear();
        incoming.clear();
    }

    public boolean enabled(Player player, String action) {
        if (plugin == null || !player.hasPermission(BASE_PERMISSION)) return false;
        if (action.equals("effect")) return player.hasPermission("farmersdelight.command.recipe") && plugin.foodInformation().effectsEnabled()
                && player.hasPermission("farmersdelight.command.effects");
        if (action.equals("share")) return mayShare(player, plugin.getConfigBoolean(true, "recipe-sharing.enabled"));
        if (!RecipeAccess.permitted(player)) return false;
        return switch (action) {
            case "view" -> true;
            case "plan" -> plugin.recipePlanning().plannerEnabled()
                    && player.hasPermission("farmersdelight.command.recipe.plan");
            case "track" -> plugin.recipePlanning().trackingEnabled()
                    && player.hasPermission("farmersdelight.command.track");
            case "save" -> RecipeModules.current().favorites();
            default -> false;
        };
    }

    static boolean mayShare(Player player, boolean enabled) {
        return enabled && RecipeAccess.permitted(player) && player.hasPermission("farmersdelight.command.recipe.share");
    }

    void execute(Player player, String action, String[] args) {
        if (!enabled(player, action)) {
            sendNoPermission(player);
            return;
        }
        if (action.equals("effect") && args.length == 3) {
            plugin.foodInformation().effects(player, args[2]);
            return;
        }
        if (action.equals("share") && args.length == 3 && List.of("on", "off").contains(args[2])) {
            var data = player.getPersistentDataContainer();
            if ("on".equals(args[2])) data.remove(MUTED);
            else data.set(MUTED, PersistentDataType.BYTE, (byte) 1);
            send(player, message(player, "links.receive_" + args[2]));
            return;
        }
        if (action.equals("effect") || args.length < 4 || args.length > 5
                || args.length == 5 && !(action.equals("plan") || action.equals("share"))) {
            send(player, message(player, "links.usage_" + action));
            return;
        }
        JumpTarget target = RecipeAccess.target(args[2], args[3]);
        if (!RecipeAccess.canView(player, target) || !supportsType(action, target.typeId())) {
            send(player, message(player, "links.unavailable"));
            return;
        }
        switch (action) {
            case "view" -> {
                if (!RecipeAccess.open(player, target, null)) send(player, message(player, "links.unavailable"));
            }
            case "share" -> share(player, target, args.length == 5 ? args[4] : null);
            case "save" -> save(player, target);
            case "plan" -> {
                int amount = args.length == 5 ? parsePositiveInt(args[4], -1) : 1;
                if (amount < 1) send(player, message(player, "links.usage_plan"));
                else plugin.recipePlanning().plan(player, target, amount);
            }
            default -> throw new IllegalArgumentException(action);
        }
    }

    private static void save(Player player, JumpTarget target) {
        RecipeBookmarks list = new RecipeBookmarks(target.typeId().equals(RecipeDiscoveryManager.TYPE_COOKING_POT));
        boolean saved = list.favoriteSnapshot(player).contains(target.recipeId()) || list.toggle(player, target.recipeId());
        send(player, message(player, saved ? "links.saved" : "links.full"));
    }

    public void share(Player sender, JumpTarget target, String recipient) {
        if (!enabled(sender, "share") || !RecipeAccess.canView(sender, target)) return;
        if (!outgoing.allowShare(sender.getUniqueId(), recipient, System.nanoTime(),
                plugin.getConfigInt(5, "recipe-sharing.cooldown-seconds"))) {
            send(sender, message(sender, "links.cooldown"));
            return;
        }
        try (var ignored = PerformanceProbe.begin(PerformanceProbe.Operation.RECIPE_SHARE)) {
            if (recipient == null) {
                sendCard(sender, target, null);
                return;
            }
            Player receiver = recipient.matches("[a-zA-Z0-9_.-]{1,32}") ? Bukkit.getPlayerExact(recipient) : null;
            if (receiver == null || receiver == sender || !sender.canSee(receiver)) {
                send(sender, message(sender, "links.not_sent"));
                return;
            }
            String name = sender.getName();
            plugin.scheduler().runForEntity(receiver, () -> {
                boolean delivered = receiver.isOnline() && enabled(receiver, "share")
                        && !receiver.getPersistentDataContainer().has(MUTED)
                        && RecipeAccess.canView(receiver, target)
                        && incoming.accept(receiver.getUniqueId(), System.nanoTime(), TimeUnit.SECONDS.toNanos(1));
                if (delivered) sendCard(receiver, target, name);
                plugin.scheduler().runForEntity(sender, () -> {
                    if (sender.isOnline()) send(sender, message(sender, delivered ? "links.sent" : "links.not_sent"));
                });
            });
        }
    }

    private void sendCard(Player viewer, JumpTarget target, String from) {
        var icon = RecipeAccess.icon(plugin, target);
        Component name = icon == null ? Component.text(target.recipeId()) : cardName(ItemUtils.getDisplayComponent(icon, viewer), 0);
        String pair = target.typeId() + " " + target.recipeId();
        String view = "/fd recipe view " + pair;
        Component card = message(viewer, from == null ? "links.preview" : "links.received",
                Map.of("player", from == null ? "" : from, "food", name))
                .appendNewline().append(button(viewer, "links.view", view, false));
        if (enabled(viewer, "track") && supportsType("track", target.typeId())) {
            card = card.appendSpace().append(button(viewer, "links.track", "/fd track " + pair, false));
        }
        if (enabled(viewer, "save") && supportsType("save", target.typeId())) {
            card = card.appendSpace().append(button(viewer, "links.save", "/fd recipe save " + pair, false));
        }
        card = card.appendSpace().append(action(viewer, "links.copy").clickEvent(ClickEvent.copyToClipboard(view)));
        if (from == null) card = card.appendSpace().append(button(viewer, "links.send", "/fd recipe share " + pair + " ", true));
        send(viewer, card);
    }

    // Keep client translations and formatting, but only the card's own buttons may perform actions.
    static Component cardName(Component name, int depth) {
        if (depth >= 32) return Component.empty();
        if (name instanceof TranslatableComponent translation) {
            if (!translation.arguments().isEmpty()) {
                name = translation.arguments(translation.arguments().stream().map(arg ->
                        arg.value() instanceof Component nested
                                ? TranslationArgument.component(cardName(nested, depth + 1)) : arg).toList());
            }
        } else if (!(name instanceof TextComponent)) {
            return Component.text(plain(name));
        }
        if (!name.children().isEmpty()) {
            name = name.children(name.children().stream().map(child -> cardName(child, depth + 1)).toList());
        }
        return name.style(name.style().clickEvent(null).hoverEvent(null).insertion(null));
    }

    List<String> amounts(String partial) {
        int maximum = plugin.recipePlanning().maxAmount();
        return prefixFilter(partial, AMOUNTS.stream().filter(n -> Integer.parseInt(n) <= maximum).toList());
    }

    List<String> complete(Player player, String action, String[] args) {
        if (!enabled(player, action)) return List.of();
        if (action.equals("effect")) return plugin.foodInformation().effectsTab(player, Arrays.copyOfRange(args, 2, args.length));
        String partial = normalize(args[args.length - 1]);
        if (args.length == 5 && action.equals("share")) return prefixFilter(partial, Bukkit.getOnlinePlayers().stream()
                .filter(p -> p != player && player.canSee(p)).map(Player::getName).toList());
        if (args.length == 5 && action.equals("plan")) {
            return supportsType(action, RecipeAccess.typeId(args[2])) ? amounts(partial) : List.of();
        }
        var discovery = plugin.getRecipeDiscoveryManager();
        if (discovery == null) return List.of();
        if (args.length == 3) {
            var types = new ArrayList<>(discovery.allRecipeKeysByType().keySet());
            types.removeIf(type -> !supportsType(action, type));
            if (action.equals("share")) types.addAll(List.of("on", "off"));
            return prefixFilter(partial, types);
        }
        if (args.length < 3) return List.of();
        String type = RecipeAccess.typeId(args[2]);
        if (args.length != 4 || !supportsType(action, type)) return List.of();
        return discovery.allRecipeKeysByType().getOrDefault(type, List.of()).stream()
                .filter(id -> id.startsWith(partial) || id.startsWith(partial, id.indexOf(':') + 1))
                .filter(id -> RecipeAccess.canView(player, new JumpTarget(type, id))).limit(80).toList();
    }

    static final class Cooldown {
        private final LinkedHashMap<UUID, Long> accepted = new LinkedHashMap<>();

        // The private preview includes a send button. Only a named delivery reserves a window.
        boolean allowShare(UUID sender, String recipient, long now, int seconds) {
            return recipient == null || accept(sender, now, TimeUnit.SECONDS.toNanos(Math.clamp(seconds, 1, 600)));
        }

        synchronized boolean accept(UUID id, long now, long delay) {
            Long previous = accepted.get(id);
            if (previous != null && now - previous < delay) return false;
            accepted.putLast(id, now);
            if (accepted.size() > 4096) accepted.pollFirstEntry();
            return true;
        }

        synchronized void clear() {
            accepted.clear();
        }
    }
}
