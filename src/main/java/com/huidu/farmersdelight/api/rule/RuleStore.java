package com.huidu.farmersdelight.api.rule;

import com.huidu.farmersdelight.api.content.ContentId;

import org.bukkit.plugin.Plugin;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/** Shared thread-safe storage for the public rule registries; not part of the public API. */
final class RuleStore<T> {

    /*
     * Keep the id index and registration order in one published snapshot. Updating two independent
     * concurrent collections can expose a rule to matching after it has been removed from the id index,
     * or leave a newly registered rule out of the ordered view. Reads use one snapshot, while writes
     * publish the complete replacement under the lock.
     */
    private volatile Snapshot<T> state = new Snapshot<>(Map.of(), List.of());
    private final IdentityHashMap<Plugin, Set<ContentId>> ownerIds = new IdentityHashMap<>();

    synchronized boolean register(ContentId id, T rule) {
        return register(null, id, rule);
    }

    synchronized boolean register(Plugin owner, ContentId id, T rule) {
        if (id == null || rule == null || owner != null && !owner.isEnabled()) {
            return false;
        }
        if (this.state.entries.containsKey(id)) {
            return false;
        }
        Map<ContentId, T> entries = new LinkedHashMap<>(this.state.entries);
        entries.put(id, rule);
        List<T> ordered = new java.util.ArrayList<>(this.state.ordered);
        ordered.add(rule);
        this.state = new Snapshot<>(Map.copyOf(entries), List.copyOf(ordered));
        if (owner != null) {
            ownerIds.computeIfAbsent(owner, ignored -> new HashSet<>()).add(id);
        }
        return true;
    }

    synchronized boolean unregister(ContentId id) {
        if (id == null) {
            return false;
        }
        T removed = this.state.entries.get(id);
        if (removed == null) {
            return false;
        }
        Map<ContentId, T> entries = new LinkedHashMap<>(this.state.entries);
        entries.remove(id);
        List<T> ordered = new java.util.ArrayList<>(this.state.ordered);
        for (int index = 0; index < ordered.size(); index++) {
            if (ordered.get(index) == removed) {
                ordered.remove(index);
                break;
            }
        }
        this.state = new Snapshot<>(Map.copyOf(entries), List.copyOf(ordered));
        ownerIds.values().removeIf(ids -> {
            ids.remove(id);
            return ids.isEmpty();
        });
        return true;
    }

    synchronized int unregisterOwner(Plugin owner) {
        Set<ContentId> ids = ownerIds.remove(owner);
        if (ids == null || ids.isEmpty()) {
            return 0;
        }
        int removed = 0;
        for (ContentId id : Set.copyOf(ids)) {
            if (unregister(id)) {
                removed++;
            }
        }
        return removed;
    }

    Optional<T> find(ContentId id) {
        return id == null ? Optional.empty() : Optional.ofNullable(this.state.entries.get(id));
    }

    Set<ContentId> ids() {
        return Collections.unmodifiableSet(Set.copyOf(this.state.entries.keySet()));
    }

    /** Registered rules in registration order, for callers whose contract promises that order. */
    List<T> ordered() {
        return this.state.ordered;
    }

    /** First rule whose predicate accepts the value; a broken rule is skipped rather than aborting the scan. */
    T firstMatching(Predicate<T> predicate) {
        if (predicate == null) {
            return null;
        }
        for (T rule : this.state.ordered) {
            try {
                if (predicate.test(rule)) {
                    return rule;
                }
            } catch (RuntimeException | LinkageError ignored) {
                // One addon's rule must not break station/crop queries for every other addon.
            }
        }
        return null;
    }

    synchronized void clearForTests() {
        this.state = new Snapshot<>(Map.of(), List.of());
        ownerIds.clear();
    }

    int size() {
        return this.state.entries.size();
    }

    private record Snapshot<T>(Map<ContentId, T> entries, List<T> ordered) {
    }
}
