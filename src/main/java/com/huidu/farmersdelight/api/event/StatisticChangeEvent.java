package com.huidu.farmersdelight.api.event;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * One accepted gameplay statistic increment, including its implicit global and detail totals.
 * This best-effort notification describes acceptance in memory, not a database commit.
 * FD queues it for the Paper main thread or Folia global region. Schedule entity access on the
 * owning thread and filter any metrics that your listener writes to avoid feedback loops.
 * Pending notifications may be discarded when collection stops.
 */
public final class StatisticChangeEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();

    private final @Nullable UUID playerId;
    private final String key;
    private final String detail;
    private final long increment;

    public StatisticChangeEvent(@Nullable UUID playerId, String key, String detail, long increment) {
        this.playerId = playerId;
        this.key = key;
        this.detail = detail;
        this.increment = increment;
    }

    /** Null for global-only increments. */
    public @Nullable UUID getPlayerId() { return playerId; }

    /** Namespaced statistic ID. */
    public String getKey() { return key; }

    /** Detail ID, or the empty string when no detail was recorded. */
    public String getDetail() { return detail; }

    /** Accepted amount before counter saturation. */
    public long getIncrement() { return increment; }

    @Override
    public @NotNull HandlerList getHandlers() { return HANDLERS; }

    public static @NotNull HandlerList getHandlerList() { return HANDLERS; }
}
