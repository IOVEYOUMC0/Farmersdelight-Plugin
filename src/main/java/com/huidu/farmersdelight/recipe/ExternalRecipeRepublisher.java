package com.huidu.farmersdelight.recipe;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.util.ShutdownGate;
import com.huidu.farmersdelight.util.scheduler.PluginTask;

import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** Coalesces one station's external recipe changes until its next global tick. */
final class ExternalRecipeRepublisher {
    private final Function<Runnable, PluginTask> enqueue;
    private final BooleanSupplier closing;
    private final Runnable load;
    private final Runnable summary;
    private boolean queued;

    ExternalRecipeRepublisher(FarmersDelightPlugin plugin, Runnable load) {
        this(task -> plugin.scheduler().runLater(task, 1L), () -> ShutdownGate.isClosing(plugin),
                load, () -> plugin.requestContentSummary());
    }

    ExternalRecipeRepublisher(Function<Runnable, PluginTask> enqueue, BooleanSupplier closing,
                              Runnable load, Runnable summary) {
        this.enqueue = enqueue;
        this.closing = closing;
        this.load = load;
        this.summary = summary;
    }

    synchronized void request() {
        if (queued) return;
        PluginTask task = enqueue.apply(this::publish);
        queued = task != null && task != PluginTask.NOOP;
    }

    private void publish() {
        // Registrations during a load belong to the next batch. Never load under the queue lock.
        synchronized (this) {
            queued = false;
        }
        if (closing.getAsBoolean()) return;
        load.run();
        summary.run();
    }
}
