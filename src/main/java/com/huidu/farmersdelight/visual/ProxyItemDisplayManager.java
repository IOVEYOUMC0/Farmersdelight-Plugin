package com.huidu.farmersdelight.visual;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.config.ConfigSectionReader;
import com.huidu.farmersdelight.api.statistics.FarmersDelightRuntimeStats.Displays;
import com.huidu.farmersdelight.util.ManagerSupport;
import com.huidu.farmersdelight.util.PeriodicStagger;
import com.huidu.farmersdelight.util.scheduler.PluginTask;
import com.huidu.farmersdelight.i18n.I18n;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.momirealms.craftengine.bukkit.plugin.BukkitCraftEngine;
import net.momirealms.craftengine.bukkit.plugin.network.BukkitNetworkManager;
import net.momirealms.craftengine.bukkit.util.EntityUtils;
import net.momirealms.craftengine.core.entity.culling.CullingData;
import net.momirealms.craftengine.core.plugin.config.Config;
import net.momirealms.craftengine.core.world.collision.AABB;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Transformation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;

public class ProxyItemDisplayManager implements ItemDisplayManager {

    private static final double DEFAULT_VIEW_DISTANCE = 64.0D;
    private static final int DEFAULT_SYNC_INTERVAL_TICKS = 20;
    private static final int DEFAULT_SYNC_BATCH_SIZE = 256;
    // Extra blocks an already-visible viewer keeps, so a player standing on the send boundary does not
    // flap between spawn and destroy on every pass. Shared policy lives in DisplayCulling.
    private static final double VIEW_HYSTERESIS = 8.0D;

    private final FarmersDelightPlugin plugin;
    private final ProxyDisplayPacketFactory packets;
    private final BukkitNetworkManager networkManager;
    private final Map<Integer, ProxyDisplay> displays = new ConcurrentHashMap<>();
    // Index of display ids by (world, chunk) so unload and player-centric visibility queries touch only
    // relevant displays. Addon API updates can move a display, so updateDisplay re-indexes atomically.
    private final Map<UUID, Map<Long, Set<Integer>>> displaysByChunk = new ConcurrentHashMap<>();
    private final Map<UUID, Player> onlinePlayers = new ConcurrentHashMap<>();
    // Reverse tracking index includes CE-culled displays for quit/world cleanup in O(tracked displays)
    // instead of scanning every proxy display on the server.
    private final Map<UUID, Set<Integer>> visibleDisplaysByPlayer = new ConcurrentHashMap<>();
    private final AtomicLong displaySnapshotVersion = new AtomicLong();
    private volatile List<ProxyDisplay> displaySnapshot = List.of();
    private volatile long displaySnapshotCachedVersion = -1L;
    // Region ticks may start the display sync task while reload or cleanup cancels it globally.
    // Volatile publishes the handle; the lock prevents concurrent callers from starting duplicate tasks.
    private volatile PluginTask syncTask;
    private final Object syncTaskLock = new Object();
    private volatile double viewDistance = DEFAULT_VIEW_DISTANCE;
    private volatile double viewDistanceSquared = DEFAULT_VIEW_DISTANCE * DEFAULT_VIEW_DISTANCE;
    // Display ViewRange metadata: the client renders the display within ~ViewRange × 64 blocks. Derived
    // from the send distance so the client's render cutoff tracks the server's send cutoff — otherwise a
    // raised view-distance would send displays the client (ViewRange fixed at 1.0 ≈ 64) refuses to draw.
    // Default 64 → 1.0, unchanged. Mirrors CE furniture's viewRange-from-config approach.
    private volatile float viewRangeMeta = 1.0f;
    private int syncIntervalTicks = DEFAULT_SYNC_INTERVAL_TICKS;
    private int syncBatchSize = DEFAULT_SYNC_BATCH_SIZE;
    private int syncCursor;
    private volatile int cullingDistance;
    // Queue create/update bursts until the next tick so displays in one chunk share a player lookup.
    // Existing viewers receive update packets synchronously; new-in-range synchronization may wait one tick.
    private final Set<ProxyDisplay> pendingSync = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean pendingSyncScheduled = new AtomicBoolean();

    // Gauges follow map membership. Event counters span the lifetime of this manager.
    private final AtomicInteger liveItems = new AtomicInteger();
    private final AtomicInteger liveTexts = new AtomicInteger();
    private final AtomicLong itemSpawnCount = new AtomicLong();
    private final AtomicLong itemUpdateCount = new AtomicLong();
    private final AtomicLong textSpawnCount = new AtomicLong();
    private final AtomicLong textUpdateCount = new AtomicLong();
    private final AtomicLong textUpdateDiffHitCount = new AtomicLong();
    private final AtomicLong destroyCount = new AtomicLong();
    private final AtomicLong viewerSpawnPacketCount = new AtomicLong();
    private final AtomicLong viewerDestroyPacketCount = new AtomicLong();
    private final AtomicLong viewerUpdatePacketCount = new AtomicLong();
    private final AtomicLong syncRunCount = new AtomicLong();
    private final long statsStartedNanos = System.nanoTime();

    public ProxyItemDisplayManager(FarmersDelightPlugin plugin) {
        this.plugin = plugin;
        this.packets = new ProxyDisplayPacketFactory();
        BukkitCraftEngine craftEngine = BukkitCraftEngine.instance();
        if (craftEngine != null) {
            this.networkManager = craftEngine.networkManager();
        } else {
            this.networkManager = null;
        }
        if (isAvailable()) {
            Bukkit.getPluginManager().registerEvents(new ProxyDisplayPlayerListener(this), plugin);
            for (Player player : Bukkit.getOnlinePlayers()) {
                onlinePlayers.put(player.getUniqueId(), player);
            }
            // reload() arms the sync pass through ensureSyncTask, which is the only path allowed to start it:
            // a second bare start here would overwrite the handle and leave the first task running untracked,
            // beyond the reach of every cancel.
            reload();
        }
    }

    @Override
    public boolean isAvailable() {
        return networkManager != null;
    }

    @Override
    public boolean isActive(int entityId) {
        return displays.containsKey(entityId);
    }

    private int allocateEntityId() {
        int entityId;
        do {
            // CraftEngine exposes Minecraft's actual global entity counter. Reserving IDs from the same
            // allocator prevents packet-only displays from ever colliding with real or CE entities.
            entityId = EntityUtils.ENTITY_COUNTER.incrementAndGet();
        } while (displays.containsKey(entityId));
        return entityId;
    }

    public void reload() {
        viewDistance = Math.max(8.0D, ConfigSectionReader.optionalDouble(
                plugin.getConfig(),
                "performance.proxy-display.view-distance", DEFAULT_VIEW_DISTANCE));
        viewDistanceSquared = viewDistance * viewDistance;
        viewRangeMeta = (float) (viewDistance / 64.0D);
        packets.reload(viewRangeMeta);
        cullingDistance = Config.entityCullingViewDistance();
        for (ProxyDisplay display : displays.values()) {
            synchronized (display) {
                display.metadataPacket = display.isText()
                        ? packets.createTextMetadataPacket(display.entityId, display.textSpec)
                        : packets.createItemMetadataPacket(display.entityId, display.itemSpec);
                display.spawnPackets = List.of(display.spawnPacket, display.metadataPacket);
                display.visibleRangePacket = packets.createViewRangePacket(display.entityId, viewRangeMeta);
                refreshCulling(display);
            }
            sendUpdateForAllViewers(display, null);
        }
        syncIntervalTicks = Math.max(1, ConfigSectionReader.optionalInt(
                plugin.getConfig(),
                "performance.proxy-display.sync-interval-ticks", DEFAULT_SYNC_INTERVAL_TICKS));
        syncBatchSize = Math.max(1, ConfigSectionReader.optionalInt(
                plugin.getConfig(),
                "performance.proxy-display.sync-batch-size", DEFAULT_SYNC_BATCH_SIZE));
        // Restart the sync task so the new interval takes effect.
        synchronized (syncTaskLock) {
            if (syncTask != null) {
                syncTask.cancel();
                syncTask = null;
            }
        }
        ensureSyncTask();
    }

    @Override
    public int createDisplay(DisplaySpec spec) {
        if (!isAvailable() || spec == null || spec.location() == null || spec.location().getWorld() == null) {
            return -1;
        }

        try {
            DisplaySpec normalizedSpec = normalize(spec);
            int entityId = allocateEntityId();
            UUID entityUuid = UUID.randomUUID();
            Object spawnPacket = packets.createItemSpawnPacket(entityId, entityUuid, normalizedSpec);
            Object metadataPacket = packets.createItemMetadataPacket(entityId, normalizedSpec);
            Object destroyPacket = packets.createDestroyPacket(entityId);
            ProxyDisplay display = new ProxyDisplay(
                    entityId,
                    entityUuid,
                    normalizedSpec,
                    null,
                    spawnPacket,
                    metadataPacket,
                    newCullable(entityId, destroyPacket)
            );
            refreshCulling(display);
            liveItems.incrementAndGet();
            displays.put(entityId, display);
            indexDisplay(display);
            markDisplaySnapshotDirty();
            ensureSyncTask();
            queueSync(display);
            itemSpawnCount.incrementAndGet();
            return entityId;
        } catch (RuntimeException | LinkageError t) {
            // A cosmetic item display must never abort the gameplay that spawns it. If building the display's
            // packets fails (e.g. wrapping the item for the metadata packet throws), returning no-display keeps
            // the caller's logic intact — otherwise a cutting board would store the item and spawn no display
            // yet leave the player's hand item unconsumed (a duplication).
            logDisplayBuildFailure("create", spec, t);
            return -1;
        }
    }

    @Override
    public int createTextDisplay(TextDisplaySpec spec) {
        if (!isAvailable() || spec == null || spec.location() == null || spec.location().getWorld() == null) {
            return -1;
        }

        TextDisplaySpec normalizedSpec = normalizeText(spec);
        int entityId = allocateEntityId();
        UUID entityUuid = UUID.randomUUID();
        Object spawnPacket = packets.createTextSpawnPacket(entityId, entityUuid, normalizedSpec);
        Object metadataPacket = packets.createTextMetadataPacket(entityId, normalizedSpec);
        Object destroyPacket = packets.createDestroyPacket(entityId);
        ProxyDisplay display = new ProxyDisplay(
                entityId,
                entityUuid,
                null,
                normalizedSpec,
                spawnPacket,
                metadataPacket,
                newCullable(entityId, destroyPacket)
        );
        refreshCulling(display);
        liveTexts.incrementAndGet();
        displays.put(entityId, display);
        indexDisplay(display);
        markDisplaySnapshotDirty();
        ensureSyncTask();
        queueSync(display);
        textSpawnCount.incrementAndGet();
        return entityId;
    }

    @Override
    public boolean updateText(int entityId, Component text) {
        if (!isAvailable() || text == null) {
            return false;
        }
        ProxyDisplay display = displays.get(entityId);
        if (display == null || !display.isText()) {
            return false;
        }
        synchronized (display) {
            if (displays.get(entityId) != display) {
                return false;
            }
            TextDisplaySpec current = display.textSpec;
            if (current.text().equals(text)) {
                textUpdateDiffHitCount.incrementAndGet();
                return true;
            }
            TextDisplaySpec updated = new TextDisplaySpec(
                    current.location(), text, current.transformation(),
                    current.backgroundColor(), current.shadowed(), current.seeThrough());
            Object metadata = packets.createTextMetadataPacket(entityId, updated);
            display.textSpec = updated;
            display.metadataPacket = metadata;
            display.spawnPackets = List.of(display.spawnPacket, metadata);
            refreshCulling(display);
        }
        sendUpdateForAllViewers(display, null);
        textUpdateCount.incrementAndGet();
        return true;
    }

    @Override
    public boolean updateDisplay(int entityId, DisplaySpec spec) {
        if (!isAvailable() || spec == null || spec.location() == null || spec.location().getWorld() == null) {
            return false;
        }

        ProxyDisplay display = displays.get(entityId);
        // Reject a handle of the wrong kind, mirroring updateText. Without this an addon passing a
        // text-display handle would overwrite that display's item/text packets with item-display ones,
        // corrupting FD's own progress text displays.
        if (display == null || display.isText()) {
            return false;
        }

        DisplaySpec previousSpec = display.itemSpec;
        DisplaySpec normalizedSpec = normalize(spec);
        // The spawn packet carries only the entity id, uuid, location and type, so it only has to be
        // rebuilt when the display actually moved. FD's item displays are stationary in a slot, so an
        // item or count change reuses the packet the display already holds. The same answer decides
        // whether a position packet is sent, a few lines below.
        boolean samePosition = previousSpec != null
                && sameDisplayPosition(previousSpec.location(), normalizedSpec.location());
        Object newSpawnPacket;
        Object newMetadataPacket;
        try {
            // Build the packets before mutating the display so a build failure leaves the old visual intact
            // and cannot propagate into the caller (see createDisplay).
            newSpawnPacket = samePosition
                    ? display.spawnPacket
                    : packets.createItemSpawnPacket(entityId, display.entityUuid, normalizedSpec);
            newMetadataPacket = packets.createItemMetadataPacket(entityId, normalizedSpec);
        } catch (RuntimeException | LinkageError t) {
            logDisplayBuildFailure("update", spec, t);
            return false;
        }
        // Only send a position (teleport) packet when the display actually moved. FD's item displays are
        // stationary in-slot — a cutting-board carve/count change updates the item + metadata, never
        // x/y/z — so this drops a redundant position packet per update. Mirrors updateText's null-position
        // path; the packet carries only x/y/z (yaw/pitch are always 0, rotation lives in the transform).
        Object positionPacket = samePosition
                ? null
                : packets.createPositionPacket(entityId, normalizedSpec.location());
        synchronized (display) {
            // destroyDisplay removes from the map before taking this monitor. Abort if it won the race;
            // otherwise destroy waits and will de-index the new location after this update completes.
            if (displays.get(entityId) != display) {
                return false;
            }
            if (!sameDisplayChunk(previousSpec.location(), normalizedSpec.location())) {
                unindexDisplayAt(entityId, previousSpec.location());
            }
            if (previousSpec.location().getWorld() != normalizedSpec.location().getWorld()) {
                destroyForAllViewers(display);
            }
            if (positionPacket != null) {
                display.positionPacket = positionPacket;
            }
            display.itemSpec = normalizedSpec;
            display.spawnPacket = newSpawnPacket;
            display.metadataPacket = newMetadataPacket;
            display.spawnPackets = List.of(display.spawnPacket, display.metadataPacket);
            refreshCulling(display);
            if (!sameDisplayChunk(previousSpec.location(), normalizedSpec.location())) {
                indexDisplayAt(entityId, normalizedSpec.location());
            }
        }
        sendUpdateForAllViewers(display, positionPacket);
        queueSync(display);
        itemUpdateCount.incrementAndGet();
        return true;
    }

    private static boolean sameDisplayPosition(Location a, Location b) {
        return a != null && b != null
                && a.getWorld() == b.getWorld()
                && a.getX() == b.getX()
                && a.getY() == b.getY()
                && a.getZ() == b.getZ();
    }

    static boolean sameDisplayChunk(Location a, Location b) {
        return a != null && b != null && a.getWorld() != null && b.getWorld() != null
                && a.getWorld().getUID().equals(b.getWorld().getUID())
                && (a.getBlockX() >> 4) == (b.getBlockX() >> 4)
                && (a.getBlockZ() >> 4) == (b.getBlockZ() >> 4);
    }

    @Override
    public void destroyDisplay(int entityId) {
        ProxyDisplay removed = displays.remove(entityId);
        if (removed != null) {
            (removed.isText() ? liveTexts : liveItems).decrementAndGet();
            synchronized (removed) {
                unindexDisplay(removed);
                destroyForAllViewers(removed);
                removed.cullable.close();
            }
            markDisplaySnapshotDirty();
            destroyCount.incrementAndGet();
            stopSyncTaskIfIdle();
        }
    }

    private void indexDisplay(ProxyDisplay display) {
        indexDisplayAt(display.entityId, display.location());
    }

    private void indexDisplayAt(int entityId, Location loc) {
        if (loc.getWorld() == null) {
            return;
        }
        displaysByChunk.computeIfAbsent(loc.getWorld().getUID(), k -> new ConcurrentHashMap<>())
                .computeIfAbsent(ManagerSupport.chunkKey(loc), k -> ConcurrentHashMap.newKeySet())
                .add(entityId);
    }

    private void unindexDisplay(ProxyDisplay display) {
        unindexDisplayAt(display.entityId, display.location());
    }

    private void unindexDisplayAt(int entityId, Location loc) {
        if (loc.getWorld() == null) {
            return;
        }
        Map<Long, Set<Integer>> byChunk = displaysByChunk.get(loc.getWorld().getUID());
        if (byChunk == null) {
            return;
        }
        long chunkKey = ManagerSupport.chunkKey(loc);
        Set<Integer> ids = byChunk.get(chunkKey);
        if (ids != null) {
            ids.remove(entityId);
            if (ids.isEmpty()) {
                byChunk.remove(chunkKey, ids);
            }
        }
    }

    @Override
    public void cleanupWorld(UUID worldId) {
        if (worldId == null) {
            return;
        }

        List<Integer> toRemove = new ArrayList<>();
        for (Map.Entry<Integer, ProxyDisplay> entry : displays.entrySet()) {
            Location location = entry.getValue().location();
            if (location.getWorld() != null && location.getWorld().getUID().equals(worldId)) {
                toRemove.add(entry.getKey());
            }
        }

        for (Integer entityId : toRemove) {
            destroyDisplay(entityId);
        }
        // destroyDisplay empties the world's inner chunk map but leaves the outer per-world entry; drop it
        // so churning uniquely-UUID'd worlds (minigame arenas, dungeon instances) does not leak empty maps.
        displaysByChunk.remove(worldId);
    }

    @Override
    public int cleanupOrphans(Set<Integer> liveIds) {
        // Iterate a snapshot of the current keys: displays created after this starts aren't in the
        // snapshot, so they're never mistaken for orphans (on Purpur the command runs on the same
        // main thread as createDisplay, so there is no interleave at all). Only remove ids no live
        // block owner still references.
        int removed = 0;
        for (Integer entityId : new ArrayList<>(displays.keySet())) {
            if (!liveIds.contains(entityId)) {
                destroyDisplay(entityId);
                removed++;
            }
        }
        return removed;
    }

    @Override
    public void cleanup() {
        synchronized (syncTaskLock) {
            if (syncTask != null) {
                syncTask.cancel();
                syncTask = null;
            }
        }

        int removed = displays.size();
        for (Integer entityId : new ArrayList<>(displays.keySet())) {
            destroyDisplay(entityId);
        }
        displaysByChunk.clear();
        pendingSync.clear();
        visibleDisplaysByPlayer.clear();
        // Re-seed instead of leaving the map empty: cleanup() is also reachable from the /fd cleanup
        // command while the manager keeps running, and this map only refills on join/teleport/respawn
        // events. An empty map would make viewer eviction paths (stale-viewer destroy, update fan-out)
        // silently miss players who were online before the cleanup, leaving ghost displays client-side.
        onlinePlayers.clear();
        for (Player player : Bukkit.getOnlinePlayers()) {
            onlinePlayers.put(player.getUniqueId(), player);
        }
        displaySnapshot = List.of();
        markDisplaySnapshotDirty();
    }

    /** A joining player is synced after a short delay so their client is past the login burst. */
    void onPlayerJoined(Player player) {
        schedulePlayerSync(player, 5L);
    }

    void onPlayerChangedWorld(Player player) {
        clearViewer(player.getUniqueId());
        schedulePlayerSync(player, 2L);
    }

    void onPlayerTeleported(Player player) {
        schedulePlayerSync(player, 2L);
    }

    void onPlayerRespawned(Player player) {
        clearViewer(player.getUniqueId());
        schedulePlayerSync(player, 2L);
    }

    void onPlayerQuit(Player player) {
        onlinePlayers.remove(player.getUniqueId());
        clearViewer(player.getUniqueId());
    }

    void onChunkUnloaded(World world, Chunk chunk) {
        Map<Long, Set<Integer>> byChunk = displaysByChunk.get(world.getUID());
        if (byChunk == null) {
            return;
        }
        long chunkKey = ManagerSupport.chunkKey(chunk.getX(), chunk.getZ());
        Set<Integer> ids = byChunk.get(chunkKey);
        if (ids == null || ids.isEmpty()) {
            return;
        }
        // Snapshot before destroying — destroyDisplay mutates this same set via unindexDisplay.
        for (Integer entityId : new ArrayList<>(ids)) {
            destroyDisplay(entityId);
        }
    }

    private void schedulePlayerSync(Player player, long delayTicks) {
        onlinePlayers.put(player.getUniqueId(), player);
        plugin.scheduler().runLaterForEntity(player, () -> syncPlayer(player), delayTicks);
    }

    private void startSyncTask() {
        syncTask = plugin.scheduler().runRepeating(this::syncAll,
                PeriodicStagger.initialDelay("display-sync", syncIntervalTicks), syncIntervalTicks);
    }

    private void ensureSyncTask() {
        synchronized (syncTaskLock) {
            if (syncTask == null) {
                startSyncTask();
            }
        }
    }

    private void stopSyncTaskIfIdle() {
        if (!displays.isEmpty()) {
            return;
        }
        synchronized (syncTaskLock) {
            if (!displays.isEmpty() || syncTask == null) {
                return;
            }
            syncTask.cancel();
            syncTask = null;
        }
    }

    private void syncAll() {
        if (!isAvailable()) {
            return;
        }
        syncRunCount.incrementAndGet();
        if (displays.isEmpty()) {
            // Self-cancel at the same point as the pass's early-return guard, not at the tail: the pass
            // returns here on every drain-to-empty (destroy, chunk unload, world cleanup), so putting the
            // check anywhere later would leave those paths spinning the task forever.
            stopSyncTaskIfIdle();
            return;
        }

        List<ProxyDisplay> snapshot = getDisplaySnapshot();
        int size = snapshot.size();
        if (size == 0) {
            syncCursor = 0;
            return;
        }

        int budget = Math.min(syncBatchSize, size);
        int start = syncCursor >= size ? 0 : syncCursor;
        int processed = 0;
        // Same-chunk displays (4 stove slots, cutting board + text) share one chunk-player lookup for
        // the whole batch. The batch runs synchronously on the main thread, so chunk player-tracking
        // cannot change mid-pass and the memo is exactly equivalent to per-display fresh calls. On Folia
        // each display is handed to its own region instead, and carries a memo private to that task.
        Map<ChunkKey, Collection<Player>> memo = plugin.scheduler().isFolia() ? null : new HashMap<>();
        // On Folia each display runs on its own region; the pass gathers what every region decided for a
        // player, so the fan-out is one entity task per player instead of one per display and player.
        SyncPass pass = plugin.scheduler().isFolia() ? new SyncPass() : null;
        try {
            for (int i = 0; i < budget; i++) {
                ProxyDisplay display = snapshot.get((start + i) % size);
                scheduleSyncDisplay(display, memo, pass);
                processed++;
            }
        } finally {
            syncCursor = (start + Math.max(1, processed)) % size;
            // Releasing the pass in a finally means a failing display cannot keep the batch from ever flushing.
            if (pass != null) {
                pass.release();
            }
        }
    }

    private void markDisplaySnapshotDirty() {
        displaySnapshotVersion.incrementAndGet();
    }

    private List<ProxyDisplay> getDisplaySnapshot() {
        long version = displaySnapshotVersion.get();
        List<ProxyDisplay> snapshot = displaySnapshot;
        if (displaySnapshotCachedVersion == version) {
            return snapshot;
        }

        List<ProxyDisplay> refreshed = new ArrayList<>(displays.values());
        List<ProxyDisplay> updated = refreshed.isEmpty() ? List.of() : Collections.unmodifiableList(refreshed);
        displaySnapshot = updated;
        displaySnapshotCachedVersion = version;
        return updated;
    }

    private void scheduleSyncDisplay(ProxyDisplay display, Map<ChunkKey, Collection<Player>> memo, SyncPass pass) {
        if (display == null) {
            return;
        }

        if (!plugin.scheduler().isFolia()) {
            syncDisplay(display, memo, null);
            return;
        }
        Location loc = display.location();
        World world = loc.getWorld();
        if (world == null) {
            destroyForAllViewers(display);
            return;
        }
        if (pass != null) {
            pass.expect();
            boolean accepted;
            try {
                accepted = plugin.scheduler().tryRunAt(world, loc.getBlockX() >> 4, loc.getBlockZ() >> 4, () -> {
                    try {
                        syncDisplay(display, new HashMap<>(), pass);
                    } finally {
                        pass.done();
                    }
                });
            } catch (RuntimeException failure) {
                pass.done();
                throw failure;
            }
            if (!accepted) {
                // The scheduler refused the task: it will never run, so its unit has to report here or the
                // batch waits for a task that does not exist.
                pass.done();
            }
            return;
        }
        plugin.scheduler().runAt(world, loc.getBlockX() >> 4, loc.getBlockZ() >> 4,
                () -> syncDisplay(display, new HashMap<>(), null));
    }

    private void queueSync(ProxyDisplay display) {
        if (display == null) {
            return;
        }
        pendingSync.add(display);
        if (pendingSyncScheduled.compareAndSet(false, true)) {
            plugin.scheduler().runLater(this::drainPendingSync, 1L);
        }
    }

    private void drainPendingSync() {
        // Reset the flag before draining: a concurrent queueSync either lands in this drain's iterator
        // or wins the CAS and schedules a fresh drain — updates are never lost, at worst one display
        // gets a redundant idempotent sync.
        pendingSyncScheduled.set(false);
        if (pendingSync.isEmpty()) {
            return;
        }
        boolean folia = plugin.scheduler().isFolia();
        // syncDisplay reads the chunk's tracked-player list, so run each group on its owning region.
        // Group by chunk to limit refreshes to changed displays and preserve the round-robin budget.
        Map<ChunkKey, List<ProxyDisplay>> byChunk = folia ? new HashMap<>() : null;
        Map<ChunkKey, Collection<Player>> memo = folia ? null : new HashMap<>();
        for (Iterator<ProxyDisplay> it = pendingSync.iterator(); it.hasNext(); ) {
            ProxyDisplay display = it.next();
            it.remove();
            if (!folia) {
                syncDisplay(display, memo, null);
                continue;
            }
            Location loc = display.location();
            World world = loc.getWorld();
            if (world == null) {
                destroyForAllViewers(display);
                continue;
            }
            byChunk.computeIfAbsent(
                    new ChunkKey(world, loc.getBlockX() >> 4, loc.getBlockZ() >> 4),
                    key -> new ArrayList<>()).add(display);
        }
        if (byChunk == null) {
            return;
        }
        for (Map.Entry<ChunkKey, List<ProxyDisplay>> entry : byChunk.entrySet()) {
            ChunkKey key = entry.getKey();
            List<ProxyDisplay> group = entry.getValue();
            // One memo per region task: the chunk lookup is shared by every display in the group, and the
            // map must not be touched from another region.
            plugin.scheduler().runAt(key.world(), key.x(), key.z(), () -> {
                Map<ChunkKey, Collection<Player>> regionMemo = new HashMap<>();
                for (ProxyDisplay display : group) {
                    syncDisplay(display, regionMemo, null);
                }
            });
        }
    }

    private record ChunkKey(World world, int x, int z) {
    }

    private void syncPlayer(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }

        UUID playerId = player.getUniqueId();
        onlinePlayers.put(playerId, player);
        Set<Integer> candidates = collectCandidateDisplayIds(player);
        for (Integer entityId : candidates) {
            ProxyDisplay display = displays.get(entityId);
            if (display != null) {
                syncDisplayForPlayer(display, player);
            }
        }

        Set<Integer> visible = visibleDisplaysByPlayer.get(playerId);
        if (visible == null || visible.isEmpty()) {
            return;
        }
        for (Integer entityId : new HashSet<>(visible)) {
            ProxyDisplay display = displays.get(entityId);
            if (display == null) {
                removeVisibleDisplay(playerId, entityId);
            } else if (!candidates.contains(entityId) && display.viewers.contains(playerId)) {
                destroyForViewer(player, display);
            }
        }
    }

    private Set<Integer> collectCandidateDisplayIds(Player player) {
        World world = player.getWorld();
        Map<Long, Set<Integer>> byChunk = displaysByChunk.get(world.getUID());
        if (byChunk == null || byChunk.isEmpty()) {
            return Set.of();
        }
        Location playerLocation = player.getLocation();
        int centerX = playerLocation.getBlockX() >> 4;
        int centerZ = playerLocation.getBlockZ() >> 4;
        int radius = candidateChunkRadius(viewDistance);
        Set<Integer> candidates = new HashSet<>();
        for (int x = centerX - radius; x <= centerX + radius; x++) {
            for (int z = centerZ - radius; z <= centerZ + radius; z++) {
                Set<Integer> ids = byChunk.get(ManagerSupport.chunkKey(x, z));
                if (ids != null) {
                    candidates.addAll(ids);
                }
            }
        }
        return candidates;
    }

    static int candidateChunkRadius(double distance) {
        return Math.max(1, (int) Math.ceil(Math.max(0.0D, distance) / 16.0D));
    }

    private void syncDisplayForPlayer(ProxyDisplay display, Player player) {
        if (display == null || displays.get(display.entityId) != display) {
            return;
        }
        UUID playerId = player == null ? null : player.getUniqueId();
        if (playerId == null || !onlinePlayers.containsKey(playerId)) {
            if (playerId != null) {
                display.cullable.removeViewer(playerId);
                removeVisibleDisplay(playerId, display.entityId);
            }
            return;
        }

        // Cheap squared-distance pre-filter: a same-world display beyond view distance that the player is not
        // viewing needs no work, so skip its chunk lookup. dx/dy/dz are only valid same-world, so a current viewer
        // or a cross-world display falls through and a stale viewer is still cleaned up below.
        Location displayLocation = display.location();
        World displayWorld = displayLocation.getWorld();
        if (displayWorld != null && Objects.equals(player.getWorld(), displayWorld)
                && !display.viewers.contains(playerId)) {
            double dx = player.getX() - displayLocation.getX();
            double dy = player.getY() - displayLocation.getY();
            double dz = player.getZ() - displayLocation.getZ();
            if (dx * dx + dy * dy + dz * dz > viewDistanceSquared) {
                return;
            }
        }

        // This is the per-player path (join/teleport/respawn/world-change, and every Folia sync). Unlike syncAll it
        // has no chunk-filtered candidate set, so gate on chunk tracking; otherwise a display in a chunk the player
        // never received would show as a floating item.
        if (isPlayerTrackingDisplayChunk(player, display) && shouldViewerSeeDisplay(player, display)) {
            spawnForViewer(player, display);
        } else if (display.viewers.contains(playerId)) {
            destroyForViewer(player, display);
        }
    }

    /**
     * One sync pass: each region task records what it decided for a player, and the last task to finish flushes
     * one entity task per player. CraftEngine's furniture handler works per player for the same reason: the
     * client-facing work is per player, so fanning out per display multiplies tasks by viewers.
     */
    private final class SyncPass {
        private final Map<UUID, List<ProxyDisplay>> pending = new ConcurrentHashMap<>();
        /** Views this player is already registered on; their CE tracker is re-checked on the player's thread. */
        private final Map<UUID, List<ProxyDisplay>> verify = new ConcurrentHashMap<>();
        private final Map<UUID, Player> viewers = new ConcurrentHashMap<>();
        private final DisplaySyncBatch batch = new DisplaySyncBatch();

        void expect() {
            batch.expect();
        }

        void queue(Player player, ProxyDisplay display) {
            viewers.putIfAbsent(player.getUniqueId(), player);
            pending.computeIfAbsent(player.getUniqueId(), key -> new CopyOnWriteArrayList<>()).add(display);
        }

        void queueVerify(Player player, ProxyDisplay display) {
            viewers.putIfAbsent(player.getUniqueId(), player);
            verify.computeIfAbsent(player.getUniqueId(), key -> new CopyOnWriteArrayList<>()).add(display);
        }

        void done() {
            if (batch.done()) {
                flush();
            }
        }

        /** The pass will hand out no further work. */
        void release() {
            if (batch.release()) {
                flush();
            }
        }

        private void flush() {
            // Both sides: a player who already watches a display only lands in `verify`, so walking `pending`
            // alone skipped the reattach check for exactly the players it exists for (a delayed CraftEngine
            // respawn packet clears the tracker and the entity stays invisible until something re-syncs it).
            Set<UUID> recipients = new HashSet<>(pending.keySet());
            recipients.addAll(verify.keySet());
            for (UUID recipientId : recipients) {
                Player player = viewers.get(recipientId);
                if (player == null) continue;
                List<ProxyDisplay> displays = pending.getOrDefault(recipientId, List.of());
                Runnable retired = () -> {
                    for (ProxyDisplay display : displays) {
                        display.cullable.removeViewer(recipientId);
                        removeVisibleDisplay(recipientId, display.entityId);
                    }
                };
                List<ProxyDisplay> toVerify = verify.getOrDefault(recipientId, List.of());
                try {
                    plugin.scheduler().runForEntity(player, () -> {
                        for (ProxyDisplay display : displays) {
                            syncDisplayForPlayer(display, player);
                        }
                        for (ProxyDisplay display : toVerify) {
                            if (display.cullable.needsReattach(recipientId, Config.enableEntityCulling())) {
                                syncDisplayForPlayer(display, player);
                            }
                        }
                    }, retired);
                } catch (RuntimeException failure) {
                    retired.run();
                }
            }
        }
    }
    private boolean isPlayerTrackingDisplayChunk(Player player, ProxyDisplay display) {
        Location location = display.location();
        World world = location.getWorld();
        if (world == null || !Objects.equals(player.getWorld(), world)) {
            return false;
        }
        // Folia invokes this on the player's entity scheduler, which may not own the display's chunk.
        // Skip chunk access there and let the following distance check determine visibility.
        if (plugin.scheduler().isFolia()) {
            return true;
        }
        int chunkX = location.getBlockX() >> 4;
        int chunkZ = location.getBlockZ() >> 4;
        if (!world.isChunkLoaded(chunkX, chunkZ)) {
            return false;
        }
        return world.getChunkAt(chunkX, chunkZ).getPlayersSeeingChunk().contains(player);
    }

    private void syncDisplay(ProxyDisplay display, Map<ChunkKey, Collection<Player>> memo, SyncPass pass) {
        if (displays.get(display.entityId) != display) {
            return;
        }
        Location loc = display.location();
        World world = loc.getWorld();
        if (world == null) {
            // Tearing the viewers down but keeping the entry registered left the display in every later pass
            // (cleanupWorld skips null worlds), so the record itself is dropped.
            destroyDisplay(display.entityId);
            return;
        }
        int chunkX = loc.getBlockX() >> 4;
        int chunkZ = loc.getBlockZ() >> 4;
        if (!world.isChunkLoaded(chunkX, chunkZ)) {
            destroyForAllViewers(display);
            return;
        }
        // Use Paper's chunk-level player tracking instead of world.getPlayers() + per-player distance
        // filter. The server already maintains "who can see this chunk" as O(1) data on the chunk
        // holder; pulling it directly skips a full-world player scan + distance loop. Mirrors CE's
        // BukkitWorld.getTrackedBy(ChunkPos) which goes through ChunkHolder.getPlayers(false).
        Collection<Player> players = memo == null
                ? world.getChunkAt(chunkX, chunkZ).getPlayersSeeingChunk()
                : memo.computeIfAbsent(new ChunkKey(world, chunkX, chunkZ),
                        key -> key.world().getChunkAt(key.x(), key.z()).getPlayersSeeingChunk());
        syncDisplay(display, players, pass);
    }

    private void syncDisplay(ProxyDisplay display, Collection<Player> players, SyncPass pass) {
        if (players.isEmpty() && display.viewers.isEmpty()) {
            return;
        }

        // Chunk-tracking rarely exceeds a handful of players, so a small list beats building a hash
        // set per display per pass; the stale-viewer loop below does a linear contains against it.
        List<UUID> desiredViewers = new ArrayList<>(players.size());
        for (Player player : players) {
            if (plugin.scheduler().isFolia()) {
                UUID playerId = player.getUniqueId();
                desiredViewers.add(playerId);
                if (display.viewers.contains(playerId)) {
                    // Already shown, so nothing has to be spawned here - but a delayed CraftEngine respawn packet
                    // can clear its tracker without telling FD, and that has to be noticed on the player's own
                    // thread. The pass collects one verification per viewer instead of a task per display.
                    if (pass != null) {
                        pass.queueVerify(player, display);
                    }
                    continue;
                }
                if (pass != null) {
                    // Deferred: the pass flushes one entity task per player for the whole batch.
                    pass.queue(player, display);
                    continue;
                }
                // Chunk candidates belong to this region; the player's distance check belongs to its entity.
                Runnable retired = () -> {
                    display.cullable.removeViewer(playerId);
                    removeVisibleDisplay(playerId, display.entityId);
                };
                try {
                    plugin.scheduler().runForEntity(player, () -> syncDisplayForPlayer(display, player), retired);
                } catch (RuntimeException failure) {
                    retired.run();
                }
                continue;
            }
            if (!shouldViewerSeeDisplay(player, display)) {
                continue;
            }

            desiredViewers.add(player.getUniqueId());
            spawnForViewer(player, display);
        }

        // display.viewers is a ConcurrentHashMap key set: its weakly-consistent iterator tolerates the
        // removals done by destroyForViewer and it.remove(), so no defensive copy is needed.
        for (Iterator<UUID> it = display.viewers.iterator(); it.hasNext(); ) {
            UUID viewerId = it.next();
            if (desiredViewers.contains(viewerId)) {
                continue;
            }
            Player player = onlinePlayers.get(viewerId);
            if (player == null) {
                player = Bukkit.getPlayer(viewerId);
            }
            if (player != null) {
                destroyForViewer(player, display);
            } else {
                display.cullable.removeViewer(viewerId);
                removeVisibleDisplay(viewerId, display.entityId);
            }
        }
    }

    private boolean shouldViewerSeeDisplay(Player player, ProxyDisplay display) {
        if (player == null || !player.isOnline()) {
            return false;
        }

        Location location = display.location();
        if (location.getWorld() == null || !Objects.equals(player.getWorld(), location.getWorld())) {
            return false;
        }

        if (!plugin.scheduler().isFolia()
                && !location.getWorld().isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4)) {
            return false;
        }

        // Already registered with CraftEngine's tracker: its culling owns visibility from here on, so neither
        // our distance math nor a removal may overrule it (a culled entity must stay tracked to be restored).
        var cePlayer = net.momirealms.craftengine.bukkit.api.BukkitAdaptor.adapt(player);
        if (cePlayer != null && cePlayer.getTrackedEntity(display.entityId) != null) {
            return true;
        }

        // Compute squared distance by hand to avoid allocating a Location per visibility check.
        // Same world is already guaranteed (see check above), so no cross-world exception; equivalent to distanceSquared.
        double dx = player.getX() - location.getX();
        double dy = player.getY() - location.getY();
        double dz = player.getZ() - location.getZ();
        // Hysteresis: a display this viewer already sees keeps a few extra blocks, so the boundary itself
        // does not turn into spawn/destroy churn every pass.
        boolean alreadyShown = display.viewers.contains(player.getUniqueId());
        return DisplayCulling.isVisible(dx * dx + dy * dy + dz * dz, viewDistance,
                alreadyShown ? VIEW_HYSTERESIS : 0.0D);
    }

    private void spawnForViewer(Player player, ProxyDisplay display) {
        synchronized (display) {
            if (displays.get(display.entityId) != display) {
                return;
            }
            var user = networkManager.getOnlineUser(player.getUniqueId());
            if (user == null || !user.isOnline()) {
                return;
            }
            try {
                if (display.cullable.addViewer(user, Config.enableEntityCulling())) {
                    visibleDisplaysByPlayer.computeIfAbsent(player.getUniqueId(),
                                    ignored -> ConcurrentHashMap.newKeySet())
                            .add(display.entityId);
                }
            } catch (RuntimeException | LinkageError failure) {
                plugin.getLogger().log(Level.WARNING,
                        "Failed to track proxy display " + display.entityId, failure);
            }
        }
    }

    private void destroyForViewer(Player player, ProxyDisplay display) {
        UUID playerId = player.getUniqueId();
        display.cullable.removeViewer(playerId);
        removeVisibleDisplay(playerId, display.entityId);
    }

    private void destroyForAllViewers(ProxyDisplay display) {
        // CE callbacks and packet sends require no Bukkit world or entity scheduler access.
        for (UUID viewerId : Set.copyOf(display.viewers)) {
            display.cullable.removeViewer(viewerId);
            removeVisibleDisplay(viewerId, display.entityId);
        }
    }

    private void sendUpdateForAllViewers(ProxyDisplay display, Object positionPacket) {
        for (UUID viewerId : display.viewers) {
            display.cullable.sendUpdate(viewerId, positionPacket != null);
        }
    }

    private ProxyDisplayCullable newCullable(int entityId, Object destroyPacket) {
        return new ProxyDisplayCullable(entityId, destroyPacket,
                packets.createViewRangePacket(entityId, DisplayCulling.CULLED_RANGE), plugin.getLogger(),
                viewerSpawnPacketCount, viewerDestroyPacketCount, viewerUpdatePacketCount);
    }

    private void refreshCulling(ProxyDisplay display) {
        Location location = display.location();
        CullingData data = null;
        if (Config.enableEntityCulling()) {
            Transformation transformation = display.isText()
                    ? display.textSpec.transformation() : display.itemSpec.transformation();
            double radius = 0.5D;
            if (display.isText()) {
                String text = PlainTextComponentSerializer.plainText().serialize(display.textSpec.text());
                int longest = 0;
                int length = 0;
                int lines = 1;
                for (int i = 0; i < text.length(); i++) {
                    if (text.charAt(i) == '\n') {
                        longest = Math.max(longest, length);
                        length = 0;
                        lines++;
                    } else {
                        length++;
                    }
                }
                // shortcut: vanilla font bounds, revisit if the API adds custom-font display dimensions.
                radius = Math.max(radius, Math.hypot(Math.max(longest, length) * 0.2D, lines * 0.3D));
            }
            data = cullingData(location, transformation, radius, cullingDistance,
                    !display.isText() || !display.textSpec.seeThrough());
        }
        if (display.positionPacket == null) {
            display.positionPacket = packets.createPositionPacket(display.entityId, location);
        }
        if (display.visibleRangePacket == null) {
            display.visibleRangePacket = packets.createViewRangePacket(display.entityId, viewRangeMeta);
        }
        display.cullable.update(display.spawnPackets, display.positionPacket, display.metadataPacket,
                display.visibleRangePacket, data);
    }

    static CullingData cullingData(Location location, Transformation transformation, double radius,
                                   int maxDistance, boolean rayTracing) {
        var translation = transformation.getTranslation();
        var scale = transformation.getScale();
        // A sphere encloses a rotated unit model and billboard text without per-frame geometry work.
        // shortcut: model-local extents are unavailable here, revisit for models larger than a unit cube.
        double extent = Math.max(0.25D, radius * Math.sqrt(3.0D)
                * Math.max(Math.abs(scale.x), Math.max(Math.abs(scale.y), Math.abs(scale.z))));
        double x = location.getX() + translation.x;
        double y = location.getY() + translation.y;
        double z = location.getZ() + translation.z;
        return new CullingData(new AABB(x - extent, y - extent, z - extent,
                x + extent, y + extent, z + extent), maxDistance, 0.25D, rayTracing);
    }

    private void logDisplayBuildFailure(String op, DisplaySpec spec, Throwable t) {
        String item = spec != null && spec.itemStack() != null ? spec.itemStack().getType().name() : "null";
        plugin.getLogger().log(Level.WARNING,
                "Skipped item display " + op + " for " + item + " so the interaction is not aborted", t);
    }

    private void clearViewer(UUID playerId) {
        if (playerId == null) {
            return;
        }
        Set<Integer> visible = visibleDisplaysByPlayer.remove(playerId);
        if (visible == null) {
            return;
        }
        for (Integer entityId : visible) {
            ProxyDisplay display = displays.get(entityId);
            if (display != null) {
                display.cullable.removeViewer(playerId);
            }
        }
    }

    private void removeVisibleDisplay(UUID playerId, int entityId) {
        Set<Integer> visible = visibleDisplaysByPlayer.get(playerId);
        if (visible == null) {
            return;
        }
        visible.remove(entityId);
        if (visible.isEmpty()) {
            visibleDisplaysByPlayer.remove(playerId, visible);
        }
    }

    private DisplaySpec normalize(DisplaySpec spec) {
        Location location = spec.location().clone();
        ItemStack itemStack = spec.itemStack().clone();
        itemStack.setAmount(1);
        return new DisplaySpec(location, itemStack, spec.itemTransform(), spec.transformation(),
                spec.interpolationDurationTicks(), spec.interpolationDelayTicks());
    }

    public Displays displaySnapshotStats() {
        return new Displays(liveItems.get(), liveTexts.get(), itemSpawnCount.get(), itemUpdateCount.get(),
                textSpawnCount.get(), textUpdateCount.get(), textUpdateDiffHitCount.get(), destroyCount.get(),
                syncRunCount.get(), viewerSpawnPacketCount.get(), viewerDestroyPacketCount.get(),
                viewerUpdatePacketCount.get(), Math.max(1L, (System.nanoTime() - statsStartedNanos) / 1_000_000L));
    }

    public List<Component> displayStatistics(Player player) {
        var stats = displaySnapshotStats();
        double seconds = stats.elapsedMillis() / 1000.0;
        long totalAttempts = stats.textUpdates() + stats.skippedTextUpdates();
        double diffRate = totalAttempts == 0 ? 0.0 : (double) stats.skippedTextUpdates() / totalAttempts * 100.0;
        return List.of(
                I18n.getComponent("command.stats_displays", player, Map.of("count", "" + stats.total(),
                        "items", "" + stats.items(), "texts", "" + stats.texts(), "seconds", decimal(seconds))),
                I18n.getComponent("command.stats_display_items", player, Map.of("spawn", "" + stats.itemSpawns(),
                        "update", "" + stats.itemUpdates(), "rate", decimal((stats.itemSpawns() + stats.itemUpdates()) / seconds))),
                I18n.getComponent("command.stats_display_text", player, Map.of("spawn", "" + stats.textSpawns(),
                        "update", "" + stats.textUpdates(), "hits", "" + stats.skippedTextUpdates(), "ratio", decimal(diffRate))),
                I18n.getComponent("command.stats_display_sync", player, Map.of("destroy", "" + stats.destroys(),
                        "runs", "" + stats.syncRuns())),
                I18n.getComponent("command.stats_display_packets", player, Map.of("spawn", "" + stats.spawnPackets(),
                        "destroy", "" + stats.destroyPackets(), "update", "" + stats.updatePackets(), "total", "" + stats.totalPackets(),
                        "rate", decimal(stats.totalPackets() / seconds))));
    }

    private static String decimal(double value) {
        return String.format(java.util.Locale.ROOT, "%.1f", value);
    }

    public List<String> debugStats() {
        return displayStatistics(null).stream().map(PlainTextComponentSerializer.plainText()::serialize).toList();
    }

    private TextDisplaySpec normalizeText(TextDisplaySpec spec) {
        return new TextDisplaySpec(
                spec.location().clone(),
                spec.text(),
                spec.transformation(),
                spec.backgroundColor(),
                spec.shadowed(),
                spec.seeThrough());
    }

    private static final class ProxyDisplay {
        private final int entityId;
        private final UUID entityUuid;
        // Written by the block's region thread in updateDisplay() and read by other region threads (player/global)
        // on the spawn/visibility path; volatile ensures cross-thread visibility, avoiding stale item/position or torn state.
        // spawnPackets is always assigned last and is a consistent immutable List, so readers see the full old or full new value.
        // Exactly one of (itemSpec, textSpec) is non-null for the lifetime of the proxy.
        private volatile DisplaySpec itemSpec;
        private volatile TextDisplaySpec textSpec;
        private final ProxyDisplayCullable cullable;
        private final Set<UUID> viewers;
        private volatile Object spawnPacket;
        private volatile Object metadataPacket;
        private volatile List<Object> spawnPackets;
        private Object positionPacket;
        private Object visibleRangePacket;

        private ProxyDisplay(int entityId, UUID entityUuid,
                             DisplaySpec itemSpec, TextDisplaySpec textSpec,
                             Object spawnPacket, Object metadataPacket,
                             ProxyDisplayCullable cullable) {
            this.entityId = entityId;
            this.cullable = cullable;
            this.viewers = cullable.viewerIds();
            this.entityUuid = entityUuid;
            this.itemSpec = itemSpec;
            this.textSpec = textSpec;
            this.spawnPacket = spawnPacket;
            this.metadataPacket = metadataPacket;
            this.spawnPackets = List.of(spawnPacket, metadataPacket);
        }

        Location location() {
            return itemSpec != null ? itemSpec.location() : textSpec.location();
        }

        boolean isText() {
            return textSpec != null;
        }
    }
}
