package com.huidu.farmersdelight.command;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.event.ReloadTarget;
import com.huidu.farmersdelight.i18n.I18n;
import org.bukkit.command.CommandSender;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static com.huidu.farmersdelight.command.CommandSupport.normalize;

final class ReloadSubCommand extends SubCommand {

    // Command tokens for tab-completion and usage, derived from ReloadTarget's primary aliases so a
    // new constant is offered automatically.
    private static final List<String> RELOAD_TARGETS = Arrays.stream(ReloadTarget.values())
            .map(ReloadTarget::eventReason)
            .toList();

    private final FarmersDelightPlugin plugin;
    // One reload at a time plus a short cooldown. A full reload blocks the tick thread for FD and then for
    // every addon on the following tick, so a second request is refused instead of stacking another stall.
    // The cooldown is read per call, so editing config.yml takes effect without a reload of its own.
    private final ReloadBusyGuard busyGuard;

    ReloadSubCommand(FarmersDelightPlugin plugin) {
        super("reload", List.of(), "farmersdelight.admin", "command.help_reload");
        this.plugin = plugin;
        // The plugin may be null: tab-completion is constructible without a server (FarmersDelightCommandTest
        // builds the command tree that way). execute() is the only path that needs the plugin, and it is never
        // reached in that setup, so the guard reads the cooldown defensively.
        this.busyGuard = new ReloadBusyGuard(
                () -> plugin == null ? 0L : plugin.reloadCooldownMillis(),
                // Monotonic: a wall-clock correction must not stretch or bypass the cooldown.
                () -> System.nanoTime() / 1_000_000L);
    }

    @Override
    void execute(CommandSender sender, String label, String[] args) {
        String token = args.length >= 2 ? normalize(args[1]) : "config";
        ReloadTarget target = ReloadTarget.fromCommand(token);
        if (target == null) {
            sendReloadUsage(sender);
            return;
        }

        // On Folia a command runs on the sender's region thread, but a reload reads/writes files and
        // republishes the whole config, both of which belong on the global thread. scheduler().run() runs
        // inline on Paper's main thread and dispatches to the global region on Folia, so the guard and the
        // report stay on one thread.
        plugin.scheduler().run(() -> runReload(sender, target));
    }

    private void runReload(CommandSender sender, ReloadTarget target) {
        // Refuse before doing any work: the caller is told to wait rather than being queued behind a pass that
        // is already occupying the tick thread. The sink travels with the request so a concurrent sender sees
        // their own refusal.
        if (!busyGuard.begin(ReloadBusyGuard.messageTo(sender))) {
            return;
        }
        // One pass, one set of figures: the previous pass's phases are dropped before any work starts.
        plugin.beginReloadPass();
        long startedNanos = System.nanoTime();
        boolean deferred = false;
        try {
            switch (target) {
                case ALL -> {
                    deferred = true;
                    plugin.reloadAll(published -> finishAsyncReload(sender, startedNanos, published));
                    return;
                }
                case CONFIG -> plugin.reloadMainConfigOnly();
                case GUI -> plugin.reloadGuiConfig();
                case LANGUAGE -> plugin.reloadLanguageFiles();
                case RECIPES -> {
                    deferred = true;
                    plugin.reloadRecipeFiles(published -> finishAsyncReload(sender, startedNanos, published));
                    return;
                }
                case ADVANCEMENTS -> plugin.reloadAdvancements();
                case LOOT -> plugin.reloadLootDatapack();
                case ENCHANT -> plugin.refreshEnchantSystem();
                case DAMAGE -> plugin.reloadDamageTypeDatapack();
                case TAGS -> plugin.reloadTags();
            }

            // Notify addons so they reload in sync. "all" already fires this inside reloadAll().
            if (!target.isAll() && target != ReloadTarget.RECIPES) {
                plugin.notifyAddonsOfReload(target.eventReason());
            }

            // The targeted pass's own wall time: a full reload fills the phase figures itself, so this is only
            // the fallback the report needs, and it is measured here where the work actually happens.
            ReloadTiming.recordTargeted(System.nanoTime() - startedNanos);

            ReloadCommandReporter.success(plugin, sender);
        } catch (Throwable failure) {
            deferred = false;
            // A reload is a sequence of file reads and config publications; one failing step must still answer
            // the sender and release the guard. The pass itself is ended in the finally below.
            String message = failure.getMessage() == null
                    ? failure.getClass().getSimpleName() : failure.getMessage();
            ReloadCommandReporter.failure(sender, message);
        } finally {
            if (!deferred) {
                plugin.endReloadPass();
                // Released even when a reload throws, so one failure cannot wedge every later reload.
                busyGuard.finish();
            }
        }
    }

    private void finishAsyncReload(CommandSender sender, long startedNanos, boolean published) {
        java.util.concurrent.atomic.AtomicBoolean finished = new java.util.concurrent.atomic.AtomicBoolean();
        Runnable cleanup = () -> {
            if (finished.compareAndSet(false, true)) {
                plugin.endReloadPass();
                busyGuard.finish();
            }
        };
        Runnable finish = () -> {
            try {
                if (published) {
                    ReloadTiming.recordTargeted(System.nanoTime() - startedNanos);
                    ReloadCommandReporter.success(plugin, sender);
                } else {
                    ReloadCommandReporter.failure(sender, "Recipe publication did not complete");
                }
            } finally {
                cleanup.run();
            }
        };
        if (sender instanceof org.bukkit.entity.Entity entity) {
            plugin.scheduler().runForEntity(entity, finish, cleanup);
        } else {
            plugin.scheduler().run(finish);
        }
    }

    @Override
    List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length != 2) {
            return List.of();
        }

        String partial = normalize(args[1]);
        List<String> completions = new ArrayList<>();
        for (String target : RELOAD_TARGETS) {
            if (target.startsWith(partial)) {
                completions.add(target);
            }
        }
        return completions;
    }

    private void sendReloadUsage(CommandSender sender) {
        sender.sendMessage(I18n.getComponent("command.reload_usage",
                Map.of("targets", String.join("|", RELOAD_TARGETS))));
    }
}
