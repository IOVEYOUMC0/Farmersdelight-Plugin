package com.huidu.farmersdelight.manager;

import org.bukkit.Location;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/** Versioned snapshot of tracked workstation locations used by the global dispatch loops. */
final class TrackedLocationSnapshot {

    private final AtomicLong version = new AtomicLong();
    private record Snapshot(long version, List<Location> locations) {}
    private volatile Snapshot snapshot;

    void invalidate() {
        version.incrementAndGet();
    }

    synchronized void clear() {
        invalidate();
        snapshot = null;
    }

    List<Location> get(Collection<Location> locations) {
        long currentVersion = version.get();
        Snapshot cached = snapshot;
        if (cached != null && cached.version() == currentVersion) {
            return cached.locations();
        }

        List<Location> refreshed = new ArrayList<>(locations == null ? 0 : locations.size());
        if (locations != null) {
            for (Location location : locations) {
                if (location != null && location.getWorld() != null) {
                    refreshed.add(location);
                }
            }
        }
        List<Location> updated = refreshed.isEmpty() ? List.of() : Collections.unmodifiableList(refreshed);
        // A slow traversal must not replace a newer snapshot or repopulate a cleared manager.
        synchronized (this) {
            if (version.get() == currentVersion) snapshot = new Snapshot(currentVersion, updated);
        }
        return updated;
    }
}
