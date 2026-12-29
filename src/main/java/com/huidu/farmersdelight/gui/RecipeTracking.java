package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.util.PerformanceProbe;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.util.ItemUtils;
import com.huidu.farmersdelight.util.scheduler.PluginTask;
import io.papermc.paper.event.player.PlayerInventorySlotChangeEvent;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.persistence.PersistentDataType;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Only subscribed players have a state, a fallback callback and a published read-only summary. */
final class RecipeTracking implements Listener {
    private static final NamespacedKey SAVED = new NamespacedKey("farmersdelight", "tracking_goal");
    private final FarmersDelightPlugin plugin;
    private final RecipePlanning service;
    private final Map<UUID, State> active = new ConcurrentHashMap<>();

    static final class State {
        final PlanningGoal goal;
        final PlanningSettings settings;
        volatile Summary summary;
        volatile PluginTask timer = PluginTask.NOOP;
        volatile boolean queued;
        volatile boolean pending;
        boolean changed;
        boolean notified;
        boolean warned;
        String locale;
        BossBar bar;

        State(PlanningGoal goal, PlanningSettings settings) {
            this.goal = goal;
            this.settings = settings;
        }

        void hide(Player player) {
            if (bar != null) player.hideBossBar(bar);
            bar = null;
        }
    }

    record Summary(String recipe, int amount, int have, int needed, int percent, boolean ready, long revision) {
        static String value(Summary current, String key) {
            return switch (key) {
                case "tracking_active" -> Boolean.toString(current != null);
                case "tracking_recipe" -> current == null ? "" : current.recipe;
                case "tracking_amount" -> current == null ? "0" : Integer.toString(current.amount);
                case "tracking_progress" -> current == null ? "0" : Integer.toString(current.percent);
                case "tracking_missing" -> current == null ? "0" : Integer.toString(current.needed - current.have);
                case "tracking_ready" -> Boolean.toString(current != null && current.ready);
                default -> "";
            };
        }
    }

    RecipeTracking(FarmersDelightPlugin plugin, RecipePlanning service) {
        this.plugin = plugin;
        this.service = service;
    }

    void reload(PlanningSettings before, PlanningSettings after) {
        if (before.tracking() && !after.tracking()) HandlerList.unregisterAll(this);
        if (!before.tracking() && after.tracking()) Bukkit.getPluginManager().registerEvents(this, plugin);
        if (!before.tracking() && !after.tracking()) return;
        for (var entry : active.entrySet()) {
            State old = entry.getValue();
            if (old.settings == after) continue;
            old.timer.cancel();
            Player player = Bukkit.getPlayer(entry.getKey());
            // While still enabled the old state is the cancellation token. Clearing or
            // replacing it must also cancel a delayed restore, even without persistence.
            if (player == null || !after.tracking()) active.remove(entry.getKey(), old);
            if (player == null) continue;
            plugin.scheduler().runLaterForEntity(player, () -> {
                if (!RecipePlanning.online(player)) return;
                old.hide(player);
                if (after.tracking()) restore(player, after, old);
            }, 1, () -> active.remove(entry.getKey(), old));
        }
        if (after.tracking() && after.persist()) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                plugin.scheduler().runLaterForEntity(player, () -> restore(player, after, null), 1);
            }
        }
    }

    void shutdown() {
        HandlerList.unregisterAll(this);
        var scheduler = plugin.schedulerOrNull();
        active.forEach((id, state) -> {
            state.timer.cancel();
            Player player = Bukkit.getPlayer(id);
            if (player != null && scheduler != null) scheduler.cleanupForEntity(player, () -> state.hide(player));
        });
        active.clear();
    }

    String placeholder(UUID player, String key) {
        State state = active.get(player);
        Summary snapshot = state == null || state.settings != service.settings() ? null : state.summary;
        return Summary.value(snapshot != null && snapshot.revision == service.revision() ? snapshot : null, key);
    }

    PlanningGoal goal(UUID player) {
        State state = active.get(player);
        return state == null || state.settings != service.settings() ? null : state.goal;
    }

    void clear(Player player) {
        State previous = active.remove(player.getUniqueId());
        if (previous != null) stop(player, previous);
        player.getPersistentDataContainer().remove(SAVED);
        player.sendMessage(I18n.getComponent("planning.cleared", player));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        PlanningSettings current = service.settings();
        if (!current.tracking() || !current.persist()) return;
        Player player = event.getPlayer();
        plugin.scheduler().runLaterForEntity(player, () -> restore(player, current, null), 1);
    }

    private void restore(Player player, PlanningSettings settings, State existing) {
        UUID id = player.getUniqueId();
        if (!sameSession(settings, existing, service.settings(), active.get(id))) return;
        Runnable discard = () -> {
            if (existing != null && service.settings() == settings) active.remove(id, existing);
        };
        if (!RecipePlanning.online(player) || !service.canTrack(player)) {
            discard.run();
            return;
        }
        var stored = player.getPersistentDataContainer();
        var type = PersistentDataType.LIST.strings();
        List<String> saved = existing == null && settings.persist() && stored.has(SAVED, type) ? stored.get(SAVED, type) : null;
        PlanningGoal selected = existing == null ? PlanningGoal.decode(saved, settings.maxAmount()) : existing.goal;
        if (selected == null || selected.amount() > settings.maxAmount() || selected.custom() && !service.canPlan(player)) {
            discard.run();
            return;
        }
        Runnable resume = () -> {
            if (!sameSession(settings, existing, service.settings(), active.get(id))) return;
            discard.run();
            if (!RecipePlanning.online(player) || saved != null && !saved.equals(stored.get(SAVED, type))) return;
            start(player, selected, false);
        };
        var pending = plugin.getRecipeDiscoveryManager().pendingView(id);
        if (pending == null) {
            resume.run();
            return;
        }
        var scheduler = plugin.scheduler();
        pending.whenComplete((ready, failure) -> {
            if (service.settings() != settings) return;
            if (failure != null || !Boolean.TRUE.equals(ready)) discard.run();
            else scheduler.runForEntity(player, resume, discard);
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        closeForDisable(event.getPlayer());
    }

    void closeForDisable(Player player) {
        State state = active.remove(player.getUniqueId());
        if (state != null) stop(player, state);
    }

    private static void stop(Player player, State state) {
        state.timer.cancel();
        state.hide(player);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSlotChange(PlayerInventorySlotChangeEvent event) {
        Player player = event.getPlayer();
        State state = active.get(player.getUniqueId());
        if (state == null) return;
        dirty(player, state);
    }

    private void dirty(Player player, State state) {
        if (state.settings != service.settings()) return;
        if (state.pending) {
            state.changed = true;
            return;
        }
        if (state.queued) return;
        state.queued = true;
        plugin.scheduler().runLaterForEntity(player, () -> {
            state.queued = false;
            if (current(player, state)) refresh(player, state, false);
        }, state.settings.debounce(), () -> state.queued = false);
    }

    private boolean current(Player player, State state) {
        return sameSession(state.settings, state, service.settings(), active.get(player.getUniqueId()))
                && RecipePlanning.online(player);
    }

    static boolean sameSession(PlanningSettings expectedSettings, State expected, PlanningSettings settings, State current) {
        return settings == expectedSettings && current == expected;
    }

    private void fallback(Player player, State state) {
        UUID id = player.getUniqueId();
        state.timer = plugin.scheduler().runLater(() -> {
            if (active.get(id) != state) return;
            Player online = Bukkit.getPlayer(id);
            if (online == null) {
                active.remove(id, state);
                return;
            }
            plugin.scheduler().runForEntity(online, () -> {
                if (!current(online, state)) return;
                if (!state.queued && !state.pending) refresh(online, state, false);
                if (current(online, state)) fallback(online, state);
            }, () -> active.remove(id, state));
        }, state.settings.refresh());
        if (active.get(id) != state || service.settings() != state.settings) state.timer.cancel();
    }

    void refreshSoon(Player player) {
        var state = active.get(player.getUniqueId());
        if (state != null) dirty(player, state);
    }

    void start(Player player, PlanningGoal goal, boolean announce) {
        if (!service.canTrack(player) || goal.custom() && !service.canPlan(player)
                || !RecipeAccess.canView(player, goal.target())) {
            if (announce) player.sendMessage(I18n.getComponent("links.unavailable", player));
            return;
        }
        State next = new State(goal, service.settings());
        if (goal.amount() < 1 || goal.amount() > next.settings.maxAmount()) return;
        State previous = active.put(player.getUniqueId(), next);
        if (previous != null) stop(player, previous);
        refresh(player, next, announce);
        if (!current(player, next)) return;
        if (next.settings.persist()) {
            player.getPersistentDataContainer().set(SAVED, PersistentDataType.LIST.strings(), goal.encode());
        }
        fallback(player, next);
    }

    private void refresh(Player player, State state, boolean announce) {
        try (var ignored = PerformanceProbe.begin(PerformanceProbe.Operation.RECIPE_TRACKING_REFRESH)) {
            PlanningGoal goal = state.goal;
            long revision = service.revision();
            if (!service.canTrack(player) || goal.custom() && !service.canPlan(player)
                    || !RecipeAccess.canView(player, goal.target())) {
                invalidate(player, state, true);
                return;
            }
            var captured = new PlanCapture(plugin, player, state.settings, goal, false, goal.custom(), true).build();
            if (captured == null) {
                invalidate(player, state, announce || state.summary != null);
                return;
            }
            state.pending = true;
            state.changed = false;
            service.calculate(player, captured.input(), goal.custom() || captured.input().parts().size() > 12, result -> {
                if (!current(player, state)) return;
                state.pending = false;
                if (!service.canTrack(player) || goal.custom() && !service.canPlan(player)) {
                    invalidate(player, state, true);
                    return;
                }
                if (state.changed || service.revision() != revision || !captured.permitted(player)) {
                    dirty(player, state);
                    return;
                }
                if (result == null || captured.limited()) {
                    busy(player, state);
                    return;
                }
                state.warned = false;
                Summary summary = new Summary(goal.target().recipeId(), goal.amount(),
                        result.allocated(), result.needed(), result.percent(), result.ready(), revision);
                Summary previous = state.summary;
                state.summary = summary;
                String locale = I18n.getPlayerLocale(player);
                if (!summary.equals(previous) || announce || !locale.equals(state.locale)) {
                    state.locale = locale;
                    update(player, state, captured, result, announce);
                }
            }, () -> state.pending = false);
        } catch (ArithmeticException budget) {
            state.pending = false;
            busy(player, state);
        } catch (RuntimeException | LinkageError unavailable) {
            invalidate(player, state, true);
        }
    }

    private void invalidate(Player player, State state, boolean notify) {
        if (active.remove(player.getUniqueId(), state)) {
            stop(player, state);
            if (notify) player.sendMessage(I18n.getComponent("planning.unsupported", player));
        }
    }

    private void busy(Player player, State state) {
        state.summary = null;
        state.hide(player);
        if (!state.warned) player.sendMessage(I18n.getComponent("planning.limit", player));
        state.warned = true;
    }

    private void update(Player player, State state, PlanCapture.Snapshot capture,
                        PlanCalculator.Result result, boolean announce) {
        PlanningGoal goal = state.goal;
        Component name = Component.text(ItemUtils.getDisplayName(capture.result(), player));
        Component text = name
                .append(I18n.getComponent("planning.summary", player, Map.of("amount", Integer.toString(goal.amount()),
                        "have", Integer.toString(result.allocated()), "need", Integer.toString(result.needed()))));
        if (result.estimate()) text = text.append(I18n.getComponent("planning.approximate", player));
        var target = goal.target();
        ClickEvent view = ClickEvent.runCommand("/fd recipe view " + target.typeId() + " " + target.recipeId());
        if (announce || state.settings.display() == PlanningSettings.Display.CHAT) {
            player.sendMessage(I18n.getComponent("planning.tracking", player).append(text)
                    .clickEvent(ClickEvent.runCommand("/fd track show")));
        }
        switch (state.settings.display()) {
            case ACTION_BAR -> player.sendActionBar(text);
            case BOSS_BAR -> {
                float progress = result.percent() / 100F;
                if (state.bar == null) {
                    state.bar = BossBar.bossBar(text, progress, BossBar.Color.GREEN, BossBar.Overlay.PROGRESS);
                    player.showBossBar(state.bar);
                } else state.bar.name(text).progress(progress);
            }
            default -> { }
        }
        if (!state.notified && result.ready()) {
            state.notified = true;
            player.sendMessage(I18n.getComponent("planning.ready", player)
                    .append(name).clickEvent(view));
        }
    }
}
