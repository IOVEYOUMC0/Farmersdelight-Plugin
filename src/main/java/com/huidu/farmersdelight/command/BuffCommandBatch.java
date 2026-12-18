package com.huidu.farmersdelight.command;

import com.huidu.farmersdelight.api.buff.CustomBuff;
import com.huidu.farmersdelight.api.buff.CustomBuffRegistry;
import com.huidu.farmersdelight.util.scheduler.RegionDispatcher;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;

/** Counts players separately from effects, including partial clears and retired entity tasks. */
record BuffCommandBatch(int succeeded, int failed, int skipped, int effects) {

    private static final BuffCommandBatch EMPTY = new BuffCommandBatch(0, 0, 0, 0);
    private static final BuffCommandBatch GRANTED = new BuffCommandBatch(1, 0, 0, 1);
    private static final BuffCommandBatch FAILED = new BuffCommandBatch(0, 1, 0, 0);
    private static final BuffCommandBatch SKIPPED = new BuffCommandBatch(0, 0, 1, 0);

    static BuffCommandBatch grant(Player target, CustomBuff buff, int level, int seconds) {
        if (CustomBuffRegistry.byId(buff.id()) != buff) return SKIPPED;
        View previous = View.read(buff, target);
        if (!CustomBuffRegistry.apply(target, buff.id(), level, seconds)) return FAILED;
        // Some providers accept a weaker dose while retaining the stronger one.
        if (previous != null && (previous.level > level || previous.level == level && previous.seconds >= seconds)
                && previous.equals(View.read(buff, target))) return SKIPPED;
        return GRANTED;
    }

    private record View(int level, int seconds) {
        static View read(CustomBuff buff, Player player) {
            try {
                return new View(buff.level(player), buff.remainingSeconds(player));
            } catch (RuntimeException | LinkageError ignored) {
                // Optional status methods cannot veto an otherwise supported grant.
                return null;
            }
        }
    }

    static BuffCommandBatch clear(Player target, CustomBuff selected) {
        int removed = 0;
        boolean failed = false;
        for (var buff : selected == null ? CustomBuffRegistry.all() : List.of(selected)) {
            try {
                if (CustomBuffRegistry.byId(buff.id()) != buff || !buff.isActive(target)) continue;
                if (CustomBuffRegistry.clear(target, buff.id()) && !buff.isActive(target)) removed++;
                else failed = true;
            } catch (RuntimeException | LinkageError failure) {
                failed = true;
            }
        }
        if (failed) return new BuffCommandBatch(0, 1, 0, removed);
        return removed == 0 ? SKIPPED : new BuffCommandBatch(1, 0, 0, removed);
    }

    private BuffCommandBatch plus(BuffCommandBatch other) {
        return new BuffCommandBatch(succeeded + other.succeeded, failed + other.failed,
                skipped + other.skipped, effects + other.effects);
    }

    static void dispatch(RegionDispatcher scheduler, List<Player> targets,
                         Function<Player, BuffCommandBatch> action, Consumer<BuffCommandBatch> complete) {
        if (targets.isEmpty()) {
            complete.accept(EMPTY);
            return;
        }
        AtomicInteger remaining = new AtomicInteger(targets.size());
        AtomicReference<BuffCommandBatch> total = new AtomicReference<>(EMPTY);
        for (Player player : targets) {
            AtomicBoolean claimed = new AtomicBoolean();
            Consumer<BuffCommandBatch> finish = result -> {
                total.updateAndGet(current -> current.plus(result));
                if (remaining.decrementAndGet() == 0) complete.accept(total.get());
            };
            try {
                scheduler.runForEntity(player, () -> {
                    if (!claimed.compareAndSet(false, true)) return;
                    BuffCommandBatch result;
                    try {
                        result = player.isOnline() ? action.apply(player) : SKIPPED;
                    } catch (RuntimeException | LinkageError failure) {
                        result = FAILED;
                    }
                    finish.accept(result);
                }, () -> {
                    if (claimed.compareAndSet(false, true)) finish.accept(SKIPPED);
                });
            } catch (RuntimeException | LinkageError failure) {
                if (claimed.compareAndSet(false, true)) finish.accept(FAILED);
            }
        }
    }
}
