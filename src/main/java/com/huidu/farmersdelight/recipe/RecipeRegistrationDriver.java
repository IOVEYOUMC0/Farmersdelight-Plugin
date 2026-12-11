package com.huidu.farmersdelight.recipe;

import com.huidu.farmersdelight.util.scheduler.PluginTask;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Drives the recipe registration rounds of this plugin.
 */
public final class RecipeRegistrationDriver {

    /** Schedules the per-tick slice; production passes the plugin's scheduler, tests pass a fake. */
    public interface TaskArm {

        PluginTask arm(Runnable tick);
    }

    /** One owner's round, the tail that runs once that owner's last entry went through, and its watcher. */
    private record OwnerRound(Object owner, RecipeRegistrationRound round, Runnable onDone,
                              RecipePublicationWatch watch) {
    }

    private final TaskArm taskArm;
    // Copy-on-write: rounds are added, replaced and retired on the recipe-state thread, while isRunning and
    // progress are read from the reload command thread.
    private volatile List<OwnerRound> rounds = List.of();
    private volatile PluginTask task = PluginTask.NOOP;
    // The pass a load call belongs to, while that call is running: the rounds it starts join this watch. Only
    // touched on the recipe-state thread, the same thread the rounds and their tails run on.
    private RecipePublicationWatch openWatch;

    public RecipeRegistrationDriver(TaskArm taskArm) {
        this.taskArm = Objects.requireNonNull(taskArm, "taskArm");
    }

    /** Whether any owner is still registering entries. */
    public boolean isRunning() {
        return !rounds.isEmpty();
    }

    /**
     * Opens the window one readiness pass belongs to: every round started until the window closes joins the
     * returned watch, which reports once all of them have published. A load whose files fit the budget publishes
     * during that very call, so a continuation registered on the watch then runs in the same tick as before.
     */
    public RecipePublicationWatch beginPublicationWatch() {
        RecipePublicationWatch watch = new RecipePublicationWatch();
        this.openWatch = watch;
        return watch;
    }

    /** Closes the window: no further round joins it, and a watch with nothing left to wait for settles. */
    public void endPublicationWatch() {
        RecipePublicationWatch watch = this.openWatch;
        this.openWatch = null;
        if (watch != null) {
            watch.closeJoining();
        }
    }

    /** i/N over the running rounds, or an empty string when there is none. */
    public String progress() {
        List<OwnerRound> current = rounds;
        if (current.isEmpty()) {
            return "";
        }
        int cursor = 0;
        int total = 0;
        for (OwnerRound entry : current) {
            cursor += entry.round().cursor();
            total += entry.round().size();
        }
        return cursor + "/" + total;
    }

    /**
     * Queues every source of one owner's reload as that owner's round, registers up to budget entries now and
     * schedules the rest; onDone runs once, on the thread that finished the round, after the last entry of the
     * last source. The sources are registered in the order they are handed over, and a round that replaces this
     * owner's previous one drops whatever that one had not reached.
     */
    public void start(Object owner, List<RecipeRegistrationRound.Segment> segments, int budget, Runnable onDone) {
        Objects.requireNonNull(owner, "owner");
        RecipeRegistrationRound fresh = new RecipeRegistrationRound(segments, budget);
        RecipePublicationWatch watch = openWatch;
        if (watch != null) {
            // The round joins before the previous one for this owner is dropped, so a replacement never settles
            // the pass before the round that replaces it has had its chance to publish.
            watch.join();
        }
        OwnerRound queued = new OwnerRound(owner, fresh, onDone == null ? () -> { } : onDone, watch);
        this.rounds = queue(owner, queued);
        runInline(fresh);
        if (!fresh.isDone() && this.rounds.contains(queued) && this.task == PluginTask.NOOP) {
            this.task = this.taskArm.arm(this::tick);
        }
    }

    /** Drops every round without registering anything else: plugin disable. */
    public void cancel() {
        dropAll();
    }

    /** Runs the first slice of the round that was just queued, without spending another round's budget. */
    private void runInline(RecipeRegistrationRound fresh) {
        try {
            fresh.run();
            retireFinished();
        } catch (RuntimeException | Error error) {
            // Loud failure: the round (and every other) is dropped so nothing half-registered keeps running, and
            // every waiting pass is told that this run is not publishing rather than waiting for a later tick.
            failWatches(error);
            dropAll();
            throw error;
        }
    }

    private void tick() {
        List<OwnerRound> current = this.rounds;
        if (current.isEmpty()) {
            stopTask();
            return;
        }
        try {
            for (OwnerRound entry : current) {
                entry.round().run();
            }
            retireFinished();
        } catch (RuntimeException | Error error) {
            failWatches(error);
            dropAll();
            throw error;
        }
    }

    /** Tells every pass that still has a round in flight that this run failed and nothing more will publish. */
    private void failWatches(Throwable error) {
        for (OwnerRound entry : this.rounds) {
            if (entry.watch() != null) {
                entry.watch().failed(error);
            }
        }
    }

    /** Retires the rounds that finished, publishing each tail and reporting it to that round's pass. */
    private void retireFinished() {
        List<OwnerRound> current = this.rounds;
        List<OwnerRound> remaining = new ArrayList<>(current.size());
        List<OwnerRound> finished = new ArrayList<>(0);
        for (OwnerRound entry : current) {
            if (entry.round().isDone()) {
                finished.add(entry);
            } else {
                remaining.add(entry);
            }
        }
        if (finished.isEmpty()) {
            return;
        }
        this.rounds = List.copyOf(remaining);
        if (remaining.isEmpty()) {
            stopTask();
        }
        Throwable firstFailure = null;
        List<FinishedRound> outcomes = new ArrayList<>(finished.size());
        for (OwnerRound entry : finished) {
            try {
                entry.onDone().run();
                outcomes.add(new FinishedRound(entry, null));
            } catch (RuntimeException | Error failure) {
                outcomes.add(new FinishedRound(entry, failure));
                if (firstFailure == null) {
                    firstFailure = failure;
                } else {
                    firstFailure.addSuppressed(failure);
                }
            }
        }
        // Run every tail before settling a watch. One failed publication must not prevent another owner that
        // finished in the same tick from publishing its immutable snapshot or leave its watch pending forever.
        for (FinishedRound outcome : outcomes) {
            RecipePublicationWatch watch = outcome.round().watch();
            if (watch == null) {
                continue;
            }
            if (outcome.failure() == null) {
                watch.published();
            } else {
                watch.failed(outcome.failure());
            }
        }
        if (firstFailure != null) {
            if (firstFailure instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw (Error) firstFailure;
        }
    }

    private record FinishedRound(OwnerRound round, Throwable failure) {
    }

    /** This owner's round replaces its own previous round; other owners' rounds are left alone. */
    private List<OwnerRound> queue(Object owner, OwnerRound queued) {
        List<OwnerRound> current = this.rounds;
        List<OwnerRound> updated = new ArrayList<>(current.size() + 1);
        boolean replaced = false;
        for (OwnerRound entry : current) {
            if (entry.owner() == owner) {
                entry.round().cancel();
                if (entry.watch() != null) {
                    entry.watch().dropped();
                }
                updated.add(queued);
                replaced = true;
            } else {
                updated.add(entry);
            }
        }
        if (!replaced) {
            updated.add(queued);
        }
        return List.copyOf(updated);
    }

    private void dropAll() {
        List<OwnerRound> current = this.rounds;
        this.rounds = List.of();
        for (OwnerRound entry : current) {
            entry.round().cancel();
            if (entry.watch() != null) {
                entry.watch().dropped();
            }
        }
        stopTask();
    }

    private void stopTask() {
        PluginTask running = this.task;
        this.task = PluginTask.NOOP;
        if (running != null && !running.isCancelled()) {
            running.cancel();
        }
    }
}
