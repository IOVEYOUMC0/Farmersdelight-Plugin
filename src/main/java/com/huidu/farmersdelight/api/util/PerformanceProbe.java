package com.huidu.farmersdelight.api.util;

import com.huidu.farmersdelight.api.FarmersDelightApi;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.Nullable;

/** Opt-in timings only; callers retain responsibility for world ownership and data consistency. */
public final class PerformanceProbe {
    public enum Operation {
        SERIALIZATION, ITEM_SERIALIZATION, SERIALIZATION_LOCK, INVENTORY_HOLDER,
        /** One recipe lookup on the cooking pot or cutting board path. */
        RECIPE_MATCH,
        /** One cooking-pot tick pass for a registered pot. */
        STATION_TICK,
        /** One list/detail screen refresh in the recipe viewer. */
        GUI_REFRESH,
        FOOD_INDEX_BUILD, FOOD_COLLECTION_LOAD, RECIPE_PLAN, RECIPE_TRACKING_REFRESH, RECIPE_SHARE, CROP_INSPECTION
    }

    @FunctionalInterface
    public interface Timing {
        void record(long nanos);
    }

    public static final class Sample implements AutoCloseable {
        private final Timing timing;
        private final long started = System.nanoTime();
        private boolean closed;

        Sample(Timing timing) { this.timing = timing; }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            timing.record(System.nanoTime() - started);
        }
    }

    private PerformanceProbe() { }

    /** Null while the operation is not sampled: no clock read or sample allocation. */
    @Nullable
    public static Sample begin(Operation operation) {
        Timing timing = FarmersDelightApi.get().performanceTiming(operation);
        return timing == null ? null : new Sample(timing);
    }

    @Nullable
    public static InventoryHolder holder(Inventory inventory) {
        try (Sample ignored = begin(Operation.INVENTORY_HOLDER)) {
            return inventory.getHolder(false);
        }
    }
}
