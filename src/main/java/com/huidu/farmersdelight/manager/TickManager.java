package com.huidu.farmersdelight.manager;

import com.huidu.farmersdelight.api.statistics.FarmersDelightRuntimeStats.Async;
import com.huidu.farmersdelight.api.statistics.FarmersDelightRuntimeStats.Hotspot;
import com.huidu.farmersdelight.api.statistics.FarmersDelightRuntimeStats.Overview;
import com.huidu.farmersdelight.api.statistics.FarmersDelightRuntimeStats.Profile;
import com.huidu.farmersdelight.api.statistics.FarmersDelightRuntimeStats.State;
import com.huidu.farmersdelight.api.statistics.FarmersDelightRuntimeStats.Timing;
import com.huidu.farmersdelight.api.util.PerformanceProbe;
import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.block.behavior.CookingPotBlockBehavior;
import com.huidu.farmersdelight.block.behavior.CookingPotBlockEntity;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.recipe.CookingPotRecipe;
import com.huidu.farmersdelight.util.BlockPosKey;
import com.huidu.farmersdelight.util.CustomBlockUtils;
import com.huidu.farmersdelight.util.ManagerSupport;
import com.huidu.farmersdelight.util.PeriodicStagger;
import com.huidu.farmersdelight.util.scheduler.AsyncSnapshot;
import com.huidu.farmersdelight.util.scheduler.PluginTask;
import net.momirealms.craftengine.bukkit.api.CraftEngineBlocks;
import net.momirealms.craftengine.core.block.ImmutableBlockState;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.UUID;
import com.huidu.farmersdelight.config.DebugCategory;

public class TickManager {

    private final FarmersDelightPlugin plugin;
    private final CookingPotEffectManager effectManager;
    private final PerformanceMonitor performanceMonitor;
    private PluginTask tickTask;
    private PluginTask cleanupTask;
    private volatile boolean running = false;
    
    // Only the global tick and shutdown touch this set. Region threads publish changes through the queue.
    private final LinkedHashSet<ActiveBlock> activeBlocks = new LinkedHashSet<>();
    private volatile int activeBlockCount;
    private record ChunkKey(UUID world, int x, int z) {}
    // Includes activations not yet drained. Serialize index changes and queue publication per chunk.
    private final Map<ChunkKey, Set<ActiveBlock>> requestedByChunk = new ConcurrentHashMap<>();
    // Producers are event-driven (GUI clicks, block interactions, chunk loads)
    // and the single consumer is tick(). FIFO drain preserves last-operation-wins semantics per block.
    private final ConcurrentLinkedQueue<PendingChange> pendingChanges = new ConcurrentLinkedQueue<>();
    private final AtomicInteger pendingAdditions = new AtomicInteger();
    private final AtomicInteger pendingRemovals = new AtomicInteger();

    private record PendingChange(ActiveBlock block, boolean add) {
    }
    private final Map<ActiveBlock, Long> lastProcessedTicks = new ConcurrentHashMap<>();
    private final Map<ActiveBlock, Long> progressDisplayLastUpdateTicks = new ConcurrentHashMap<>();
    // Heat source checks (two CE state fetches: isHeatSource + isConductor) are cached per block and
    // only refreshed every HEAT_SOURCE_CHECK_INTERVAL_TICKS; a block-below heat source rarely changes.
    private final Map<ActiveBlock, Long> heatSourceLastCheckTicks = new ConcurrentHashMap<>();
    private static final int HEAT_SOURCE_CHECK_INTERVAL_TICKS = 10;
    // Blocks whose pass is already handed to their region; the guard expires a claim whose task never ran.
    private final InFlightGuard<ActiveBlock> scheduledActiveBlocks = new InFlightGuard<>();
    // Which activation each tracked block is currently on; see ActivationGenerations for why membership alone
    // is not enough to decide whether an already-submitted work pass may still run.
    private final ActivationGenerations<ActiveBlock> activeGenerations = new ActivationGenerations<>();
    private List<ActiveBlock> smallSnapshot = List.of();
    private volatile int snapshotActiveBlocks;
    private volatile int activeCookingPotCount;
    private boolean activeBlockLimitWarningShown;
    private int cleanupCursor;
    // Reload-written on the reload/command thread, read by the global tick thread — volatile for a
    // happens-before edge (Folia keeps reload on a different thread than the tick).
    private volatile int cookingPotTickBudget = 512;
    private volatile int cookingPotProgressDisplayUpdateIntervalTicks = 8;
    private volatile int cookingPotProgressDisplayDisableAboveActivePots = 512;
    private volatile int activeBlockWarningThreshold = 1000;
    private final AtomicLong foliaTickClock = new AtomicLong();

    private static final int TICK_INTERVAL = 4;
    private static final int DEFAULT_ACTIVE_BLOCK_WARNING_THRESHOLD = 1000;
    private static final int CLEANUP_INTERVAL = 6000;
    // Bounds how many region tasks one cleanup run submits; see scheduleCookingPotCleanup.
    private static final int CLEANUP_DISPATCH_BUDGET = 128;
    private static final int DEFAULT_COOKING_POT_TICK_BUDGET = 512;
    // Max catch-up ticks applied in one pass, large enough that tick-budget-starved pots do not lose elapsed
    // cooking time. A pass still finishes cooking at most once (tickCookingPot caps progress at the recipe
    // duration and uses a single if, not a loop), and previousTick is reset on (re)activation and refreshed on
    // selection, so catch-up never includes unloaded time. The cap bounds elapsedTicks*2 in the cooldown branch.
    private static final int MAX_ELAPSED_TICKS = 72_000;
    public TickManager(FarmersDelightPlugin plugin) {
        this.plugin = plugin;
        this.effectManager = new CookingPotEffectManager(plugin);
        this.performanceMonitor = new PerformanceMonitor(plugin);
        reloadConfig();
    }

    public void reloadConfig() {
        effectManager.reloadConfig();
        cookingPotTickBudget = Math.max(1, plugin.getConfigInt(DEFAULT_COOKING_POT_TICK_BUDGET,
                "cooking-pot.tick-budget",
                "performance.cooking-pot-tick-budget"));
        cookingPotProgressDisplayUpdateIntervalTicks = Math.max(1,
                plugin.getCookingPotProgressDisplayUpdateIntervalTicks());
        cookingPotProgressDisplayDisableAboveActivePots = Math.max(0,
                plugin.getCookingPotProgressDisplayDisableAboveActivePots());
        activeBlockWarningThreshold = Math.max(1, plugin.getConfigInt(DEFAULT_ACTIVE_BLOCK_WARNING_THRESHOLD,
                "performance.warnings.active-block-threshold",
                "performance.max-active-blocks-warning"));
        performanceMonitor.reloadConfig();
    }

    public void start() {
        if (running) return;
        running = true;
        
        tickTask = plugin.scheduler().runRepeating(this::tick, 1L, TICK_INTERVAL);
        cleanupTask = plugin.scheduler().runRepeating(this::performCleanup,
                PeriodicStagger.initialDelay("tick-cleanup", CLEANUP_INTERVAL), CLEANUP_INTERVAL);
        I18n.logDetail(DebugCategory.STARTUP, "tick.started", "interval", TICK_INTERVAL);
    }

    public void stop() {
        running = false;
        performanceMonitor.stop();
        if (tickTask != null) {
            tickTask.cancel();
            tickTask = null;
        }
        if (cleanupTask != null) {
            cleanupTask.cancel();
            cleanupTask = null;
        }
        
        requestedByChunk.clear();
        synchronized (activeBlocks) {
            activeBlocks.clear();
            activeGenerations.clear();
            smallSnapshot = List.of();
            activeBlockCount = snapshotActiveBlocks = activeCookingPotCount = 0;
        }
        while (pollChange() != null) {
            // Drain via the counted path even if a region is still retiring.
        }
        lastProcessedTicks.clear();
        progressDisplayLastUpdateTicks.clear();
        heatSourceLastCheckTicks.clear();
        scheduledActiveBlocks.clear();
        effectManager.cleanup();

        I18n.logDetail(DebugCategory.STARTUP, "tick.stopped");
    }
    
    private void performCleanup() {
        performanceMonitor.checkPooledWarnings();
        performanceMonitor.pruneOldWarnings();
        if (plugin.scheduler().isFolia()) {
            scheduleCookingPotCleanup();
            return;
        }

        int cleanedCount = sweepInvalidCookingPotBlockEntities();

        if (cleanedCount > 0) {
            I18n.logInfo("tick.cleanup_completed", "count", cleanedCount);
        }
    }

    // The tracked block-entity set can hold thousands of entries, and submitting all of them in one tick spikes
    // the region scheduler. Each run covers CLEANUP_DISPATCH_BUDGET entries from a rotating cursor, so every
    // entry is still reached across successive runs (a stale entry merely survives one more interval).
    private void scheduleCookingPotCleanup() {
        List<Location> locations = CookingPotBlockBehavior.getBlockEntityLocations();
        int size = locations.size();
        if (size == 0) {
            cleanupCursor = 0;
            return;
        }
        int budget = Math.min(CLEANUP_DISPATCH_BUDGET, size);
        int start = cleanupCursor >= size ? 0 : cleanupCursor;

        for (int processed = 0; processed < budget; processed++) {
            Location location = locations.get((start + processed) % size);
            if (location == null || location.getWorld() == null) {
                continue;
            }
            try {
                plugin.scheduler().runAt(location, () -> cleanupCookingPotBlockEntity(
                        location.getWorld(),
                        new BlockPosKey(location)
                ));
            } catch (RuntimeException ignored) {
            }
        }

        cleanupCursor = (start + Math.max(1, budget)) % size;
    }

    /**
     * Bounded sweep of the tracked cooking pots for the single-threaded (Paper) path.
     */
    private int sweepInvalidCookingPotBlockEntities() {
        int total = 0;
        List<World> worlds = Bukkit.getWorlds();
        for (World world : worlds) {
            if (world != null) {
                total += CookingPotBlockBehavior.getBlockEntityCount(world);
            }
        }
        if (total == 0) {
            cleanupCursor = 0;
            return 0;
        }

        if (total <= CLEANUP_DISPATCH_BUDGET) {
            int cleaned = 0;
            for (World world : worlds) {
                if (world == null) {
                    continue;
                }
                cleaned += sweepInvalidCookingPotBlockEntities(world);
            }
            cleanupCursor = 0;
            return cleaned;
        }

        List<PendingCleanup> pending = new ArrayList<>(total);
        for (World world : worlds) {
            if (world == null) {
                continue;
            }
            for (Map.Entry<BlockPosKey, CookingPotBlockEntity> entry : CookingPotBlockBehavior.getBlockEntityEntries(world)) {
                pending.add(new PendingCleanup(world, entry.getKey()));
            }
        }

        int size = pending.size();
        SweepWindow window = SweepWindow.of(size, cleanupCursor, CLEANUP_DISPATCH_BUDGET);
        cleanupCursor = window.nextCursor();
        if (window.count() == 0) {
            return 0;
        }

        int cleaned = 0;
        for (int processed = 0; processed < window.count(); processed++) {
            PendingCleanup entry = pending.get(window.indexAt(processed));
            try {
                if (cleanupInvalidCookingPotBlockEntity(entry.world(), entry.posKey())) {
                    cleaned++;
                }
            } catch (Throwable t) {
                // The CE state lookup reads the chunk and can run other plugins' listeners; their failure
                // leaves this entry tracked for a later run instead of aborting the sweep.
                performanceMonitor.warnCleanupFailure(entry.world(), entry.posKey(), t);
            }
        }

        return cleaned;
    }

    private int sweepInvalidCookingPotBlockEntities(World world) {
        int cleaned = 0;
        for (Map.Entry<BlockPosKey, CookingPotBlockEntity> entry : CookingPotBlockBehavior.getBlockEntityEntries(world)) {
            BlockPosKey posKey = entry.getKey();
            try {
                if (cleanupInvalidCookingPotBlockEntity(world, posKey)) {
                    cleaned++;
                }
            } catch (Throwable t) {
                // The CE state lookup reads the chunk and can run other plugins' listeners; their failure
                // leaves this entry tracked for a later run instead of aborting the sweep.
                performanceMonitor.warnCleanupFailure(world, posKey, t);
            }
        }
        return cleaned;
    }

    /** One tracked pot captured for the rotating cleanup sweep. */
    private record PendingCleanup(World world, BlockPosKey posKey) {
    }

    private void cleanupCookingPotBlockEntity(World world, BlockPosKey posKey) {
        try {
            cleanupInvalidCookingPotBlockEntity(world, posKey);
        } catch (Throwable t) {
            performanceMonitor.warnCleanupFailure(world, posKey, t);
        }
    }

    private boolean cleanupInvalidCookingPotBlockEntity(World world, BlockPosKey posKey) {
        if (world == null || posKey == null) {
            return false;
        }

        // hasCookingPotBehavior reads the CraftEngine state through the chunk, and a non-resident chunk would load
        // synchronously, firing that chunk's entity-load events. Cleanup is a background chore, so a non-resident
        // chunk is skipped and revisited by a later run.
        if (!world.isChunkLoaded(posKey.x() >> 4, posKey.z() >> 4)) {
            return false;
        }

        if (!CookingPotBlockBehavior.hasCookingPotBehavior(world, posKey)) {
            CookingPotBlockBehavior.removeBlockEntity(world, posKey);
            return true;
        }
        return false;
    }
    
    public void markActive(World world, BlockPosKey posKey, BlockType type) {
        if (world == null || posKey == null || type == null) return;
        requestChange(new ActiveBlock(world.getUID(), world, posKey, type), true);
    }

    public void markInactive(World world, BlockPosKey posKey, BlockType type) {
        if (world == null || posKey == null || type == null) return;
        requestChange(new ActiveBlock(world.getUID(), world, posKey, type), false);
    }

    private void requestChange(ActiveBlock block, boolean add) {
        ChunkKey chunk = new ChunkKey(block.worldId(), block.posKey().x() >> 4, block.posKey().z() >> 4);
        requestedByChunk.compute(chunk, (ignored, current) -> {
            if (add) {
                if (current == null) current = new HashSet<>();
                current.add(block);
            } else if (current != null) {
                current.remove(block);
            }
            enqueueChange(block, add);
            return current == null || current.isEmpty() ? null : current;
        });
    }

    private void unload(ChunkKey chunk) {
        requestedByChunk.computeIfPresent(chunk, (ignored, blocks) -> {
            for (ActiveBlock block : blocks) enqueueChange(block, false);
            return null;
        });
    }

    // Account before publication and after removal so concurrent polls never report a negative depth.
    private void enqueueChange(ActiveBlock block, boolean add) {
        (add ? pendingAdditions : pendingRemovals).incrementAndGet();
        pendingChanges.add(new PendingChange(block, add));
    }

    private PendingChange pollChange() {
        PendingChange change = pendingChanges.poll();
        if (change != null) (change.add() ? pendingAdditions : pendingRemovals).decrementAndGet();
        return change;
    }

    /**
     * Queues removal of every tracked block in one unloading chunk.
     */
    public void markInactiveInChunk(World world, int chunkX, int chunkZ) {
        if (world == null) {
            return;
        }
        unload(new ChunkKey(world.getUID(), chunkX, chunkZ));
    }

    /**
     * Queues removal of every tracked block in a world that is unloading. ActiveBlock holds a strong
     * World reference, and the per-behaviour cleanupWorld methods drop their own maps directly rather
     * than routing through markInactive, so without this the entries stay forever: the World is retained
     * and the tick loop's idle fast path can never fire again because the set is never empty.
     */
    public void cleanupWorld(UUID worldId) {
        if (worldId == null) {
            return;
        }
        effectManager.cleanupWorld(worldId);
        for (ChunkKey chunk : requestedByChunk.keySet()) {
            if (worldId.equals(chunk.world())) unload(chunk);
        }
    }

    /** Drops the effect budget/viewer context of one unloading chunk; the map is otherwise never cleared. */
    public void cleanupEffectChunk(World world, int blockX, int blockZ) {
        if (world == null) {
            return;
        }
        effectManager.cleanupChunk(world.getUID(), ManagerSupport.chunkKey(blockX >> 4, blockZ >> 4));
    }

    private void tick() {
        if (!running) return;
        // Idle fast path: nothing active, nothing queued, stats off — skip the pass entirely.
        // CLQ.isEmpty is a single head-node probe.
        if (activeBlockCount == 0 && pendingChanges.isEmpty() && !performanceMonitor.isRecording()) {
            return;
        }
        PerformanceMonitor.Session profile = performanceMonitor.recording();
        long startedNanos = profile == null ? 0L : System.nanoTime();
        int size = 0;
        int processed = 0;
        try {
            long currentTick = advanceCurrentTick();
            boolean folia = plugin.scheduler().isFolia();

            List<ActiveBlock> window;
            synchronized (activeBlocks) {
                if (!running) return;
                window = selectWindow(currentTick);
                size = snapshotActiveBlocks;
            }
            if (window.isEmpty()) return;

            if (size > activeBlockWarningThreshold) {
                if (!activeBlockLimitWarningShown) {
                    activeBlockLimitWarningShown = true;
                    plugin.getLogger().warning(I18n.formatNamedArgs("console.performance.active_blocks_exceeded",
                            "threshold", activeBlockWarningThreshold,
                            "count", size));
                }
            } else {
                activeBlockLimitWarningShown = false;
            }

            for (ActiveBlock activeBlock : window) {
                processActiveBlock(activeBlock, currentTick, folia);
                processed++;
            }
        } finally {
            if (profile != null) {
                profile.recordPass(System.nanoTime() - startedNanos, size, processed);
            }
        }
    }

    private List<ActiveBlock> selectWindow(long currentTick) {
        boolean changed = false;
        PendingChange change;
        // A busy producer cannot indefinitely extend this pass.
        long remaining = (long) pendingAdditions.get() + pendingRemovals.get();
        while (remaining-- > 0 && (change = pollChange()) != null) {
            if (change.add()) {
                if (activeBlocks.add(change.block())) {
                    changed = true;
                    activeBlockCount = activeBlocks.size();
                    // A fresh activation gets a fresh generation, so a pass submitted for the previous
                    // one stops being current the moment it is superseded.
                    activeGenerations.activate(change.block());
                    if (change.block().type() == BlockType.COOKING_POT) {
                        activeCookingPotCount++;
                    }
                }
                lastProcessedTicks.putIfAbsent(change.block(), currentTick);
            } else {
                if (activeBlocks.remove(change.block())) {
                    changed = true;
                    activeBlockCount = activeBlocks.size();
                    if (change.block().type() == BlockType.COOKING_POT) {
                        activeCookingPotCount--;
                    }
                }
                activeGenerations.deactivate(change.block());
                lastProcessedTicks.remove(change.block());
                progressDisplayLastUpdateTicks.remove(change.block());
                heatSourceLastCheckTicks.remove(change.block());
                scheduledActiveBlocks.release(change.block());
            }
        }
        snapshotActiveBlocks = activeBlocks.size();
        int budget = cookingPotTickBudget;
        if (snapshotActiveBlocks <= budget) {
            if (changed || smallSnapshot.size() != snapshotActiveBlocks) smallSnapshot = List.copyOf(activeBlocks);
            return smallSnapshot;
        }
        smallSnapshot = List.of();
        return rotateWindow(activeBlocks, budget);
    }

    // Moving an existing key to the tail leaves unserved entries at the head even during continuous churn.
    static <T> List<T> rotateWindow(LinkedHashSet<T> active, int budget) {
        int count = Math.min(active.size(), budget);
        List<T> window = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            T next = active.getFirst();
            active.addLast(next);
            window.add(next);
        }
        return window;
    }

    public long startPerformanceProfile(PerformanceMonitor.Feature feature) {
        return performanceMonitor.start(feature);
    }

    public PerformanceSnapshot finishPerformanceProfile(long id) {
        PerformanceMonitor.Snapshot snapshot = performanceMonitor.finish(id);
        return snapshot == null ? null : getPerformanceSnapshot(snapshot);
    }

    public PerformanceProbe.Timing performanceTiming(PerformanceProbe.Operation operation) {
        return performanceMonitor.timing(switch (operation) {
            case SERIALIZATION -> PerformanceMonitor.Feature.SERIALIZATION;
            case ITEM_SERIALIZATION -> PerformanceMonitor.Feature.ITEM_SERIALIZATION;
            case SERIALIZATION_LOCK -> PerformanceMonitor.Feature.SERIALIZATION_LOCK;
            case INVENTORY_HOLDER -> PerformanceMonitor.Feature.INVENTORY_HOLDER;
            case RECIPE_MATCH -> PerformanceMonitor.Feature.RECIPE_MATCH;
            case STATION_TICK -> PerformanceMonitor.Feature.STATION_TICK;
            case GUI_REFRESH -> PerformanceMonitor.Feature.GUI_REFRESH;
        });
    }

    public PerformanceProbe.Timing recipeFillTiming() {
        return performanceMonitor.timing(PerformanceMonitor.Feature.RECIPE_FILL);
    }

    PerformanceMonitor.Timing featureTiming(PerformanceMonitor.Feature feature) {
        return performanceMonitor.timing(feature);
    }

    /**
     * Throttled report of a failure raised while ticking one block, shared with the skillet and stove
     * managers: their tick tasks run on the same cadence and need the same per-world throttle.
     */
    void warnFeatureFailure(String feature, String message, World world, Throwable failure) {
        performanceMonitor.warnFeatureFailure(feature, message, world, failure);
    }

    public PerformanceSnapshot getPerformanceSnapshot() {
        return getPerformanceSnapshot(performanceMonitor.snapshot());
    }

    /** Polling must not copy profiling histories or enumerate pending changes. */
    public Overview runtimeOverview(AsyncSnapshot pool) {
        var activity = performanceMonitor.activity();
        return new Overview(activeBlockCount, snapshotActiveBlocks, pendingAdditions.get(),
                pendingRemovals.get(), cookingPotTickBudget, TICK_INTERVAL, activity.state(),
                new Async(pool.submitted(), pool.completed(), pool.rejected(), pool.queueDepth()),
                activity.lastActiveBlocks());
    }

    private PerformanceSnapshot getPerformanceSnapshot(PerformanceMonitor.Snapshot profile) {
        return new PerformanceSnapshot(
                profile.pass().calls(),
                profile.pass().totalNanos(),
                profile.pass().lastNanos(),
                profile.pass().maxNanos(),
                profile.lastActiveBlocks(),
                profile.lastProcessedBlocks(),
                activeBlockCount,
                snapshotActiveBlocks,
                pendingAdditions.get(),
                pendingRemovals.get(),
                cookingPotTickBudget,
                TICK_INTERVAL,
                profile.active(),
                profile.pass().historyNanos(),
                profile.blockNanos(),
                profile.features(),
                profile.elapsedNanos(),
                profile.omittedHotspotCalls()
        );
    }

    private void processActiveBlock(ActiveBlock activeBlock, long currentTick, boolean folia) {
        World world = activeBlock.world();
        if (world == null) return;

        if (folia) {
            Long generation = activeGenerations.current(activeBlock);
            if (generation == null) {
                // Deactivated between the snapshot being taken and this pass reaching it.
                return;
            }
            // The claim is released by the region task itself; the guard also expires it, so a pass the region
            // accepted but never ran does not leave this block marked forever.
            long claim = scheduledActiveBlocks.tryAdd(activeBlock, currentTick);
            if (claim == 0L) {
                return;
            }
            int chunkX = activeBlock.posKey().x() >> 4;
            int chunkZ = activeBlock.posKey().z() >> 4;
            try {
                plugin.scheduler().runAt(world, chunkX, chunkZ, () -> {
                    try {
                        processActiveBlockInRegion(activeBlock, world, getCurrentTick(), generation);
                    } finally {
                        scheduledActiveBlocks.complete(activeBlock, claim);
                    }
            });
        } catch (RuntimeException e) {
            scheduledActiveBlocks.complete(activeBlock, claim);
        }
        return;
        }

        processActiveBlockInRegion(activeBlock, world, currentTick, null);
    }

    /**
     * Work pass for one tracked block.
     *
     * @param generation the activation this pass belongs to, or null when the caller already ran on
     * the tick thread with a snapshot taken in the same pass (nothing can have superseded it)
     */
    private void processActiveBlockInRegion(ActiveBlock activeBlock, World world, long currentTick,
                                            Long generation) {
        if (!running || (generation != null && !activeGenerations.isCurrent(activeBlock, generation))) {
            return;
        }

        BlockPosKey posKey = activeBlock.posKey();
        if (!world.isChunkLoaded(posKey.x() >> 4, posKey.z() >> 4)) {
            return;
        }

        try {
            if (Objects.requireNonNull(activeBlock.type()) == BlockType.COOKING_POT) {
                PerformanceMonitor.Session profile = performanceMonitor.recording();
                PerformanceMonitor.Timing timing = profile == null ? null
                        : profile.timings.get(PerformanceMonitor.Feature.COOKING_POT);
                long started = timing == null ? 0L : System.nanoTime();
                try {
                    tickCookingPot(activeBlock, world, posKey, consumeElapsedTicks(activeBlock, currentTick), currentTick);
                } finally {
                    if (timing != null) {
                        long cost = System.nanoTime() - started;
                        timing.record(cost);
                        profile.recordBlockCost(activeBlock.worldId(), posKey, cost);
                    }
                }
            } else {
                throw new IllegalArgumentException("Unexpected value: " + activeBlock.type());
            }
        } catch (Exception e) {
            // Throttled per world and type: this runs every TICK_INTERVAL ticks, so an unthrottled report
            // would print one line per affected block per pass.
            performanceMonitor.warnFeatureFailure("tick-" + activeBlock.type(), I18n.formatNamedArgs(
                    "console.tick.error_ticking",
                    "type", activeBlock.type(),
                    "pos", posKey,
                    "error", e.getMessage()), world, e);
        }
    }

    private int consumeElapsedTicks(ActiveBlock activeBlock, long currentTick) {
        Long previousTick = lastProcessedTicks.put(activeBlock, currentTick);
        if (previousTick == null) {
            return TICK_INTERVAL;
        }
        long elapsed = currentTick - previousTick;
        if (elapsed <= 0L) {
            return TICK_INTERVAL;
        }
        return (int) Math.min(MAX_ELAPSED_TICKS, elapsed);
    }

    private long getCurrentTick() {
        if (plugin.scheduler().isFolia()) {
            return foliaTickClock.get();
        }
        return Bukkit.getCurrentTick();
    }

    private long advanceCurrentTick() {
        if (plugin.scheduler().isFolia()) {
            return foliaTickClock.addAndGet(TICK_INTERVAL);
        }
        return Bukkit.getCurrentTick();
    }

    private void tickCookingPot(ActiveBlock activeBlock, World world, BlockPosKey posKey,
                                int elapsedTicks, long currentTick) {
        try (PerformanceProbe.Sample ignored = PerformanceProbe.begin(PerformanceProbe.Operation.STATION_TICK)) {
            Block block = world.getBlockAt(posKey.x(), posKey.y(), posKey.z());
        ImmutableBlockState state = CraftEngineBlocks.getCustomBlockState(block);

        if (state == null || state.isEmpty()) {
            // A /ce reload unbinds custom states for its parse window, making them unresolvable while the
            // injected server block is still in the world. Skip the tick and keep everything registered:
            // deleting here would destroy a live pot's contents mid-reload.
            if (CraftEngineBlocks.isCustomBlock(block)) {
                return;
            }
            unregisterCookingPotBlock(activeBlock, world, posKey);
            // Keep the CE-side stored NBT: only the break/removal callbacks delete data. A block replaced
            // behind CE's back (WorldEdit /setblock) just leaves inert leftover NBT behind.
            CookingPotBlockBehavior.removeBlockEntity(world, posKey, false);
            return;
        }

        // Resolve the behavior once from the already-fetched state; a null result also answers "no longer a
        // cooking pot", so this replaces a second getBlockAt + CE custom-state fetch per pot per tick.
        CookingPotBlockBehavior behavior = CustomBlockUtils.getBehavior(state, CookingPotBlockBehavior.class);
        if (behavior == null) {
            unregisterCookingPotBlock(activeBlock, world, posKey);
            // The block is no longer a cooking pot (replaced by a different block that bypassed the CE break
            // callbacks); retire its floating progress display + recipe-name cache instead of leaving them to
            // linger until the periodic sweep.
            CookingPotBlockBehavior.removeProgressDisplay(world, posKey);
            return;
        }
        
        CookingPotBlockEntity entity = CookingPotBlockBehavior.getBlockEntity(world, posKey);
        if (entity == null) {
            unregisterCookingPotBlock(activeBlock, world, posKey);
            CookingPotBlockBehavior.removeProgressDisplay(world, posKey);
            return;
        }

        // Advance buffer -> output during the pot tick instead of relying on GUI refresh or manual pickup.
        entity.tryMovePendingToOutput();

        // An empty pot can still be mid-cook: the player (or a hopper) can strip every ingredient while the
        // idle progress regresses in that state. Keep the pot registered until
        // the progress has decayed to 0, otherwise the bar freezes at its last value forever.
        if (!entity.hasStoredContents() && entity.getCookingProgress() <= 0) {
            unregisterCookingPotBlock(activeBlock, world, posKey);
            CookingPotBlockBehavior.removeProgressDisplay(world, posKey);
            return;
        }

        boolean hasHeat;

        Long lastHeatCheck = heatSourceLastCheckTicks.get(activeBlock);
        long currentTickForHeat = currentTick;
        if (lastHeatCheck != null && currentTickForHeat - lastHeatCheck < HEAT_SOURCE_CHECK_INTERVAL_TICKS) {
            hasHeat = entity.hasHeatSource();
        } else {
            // Resolved only on a cache miss: world.getBlockAt builds a Location per call, and at the default
            // 10-tick interval against a 4-tick pass the cached branch answers two passes out of three.
            Block blockBelow = world.getBlockAt(posKey.x(), posKey.y() - 1, posKey.z());
            // Pre-fetch the CE state of blockBelow once, then share it across isHeatSource
            // and isConductor to avoid two independent CraftEngineBlocks.getCustomBlockState()
            // calls on the same block.
            ImmutableBlockState belowState = CraftEngineBlocks.getCustomBlockState(blockBelow);
            hasHeat = plugin.getHeatSourceConfig().isHeatSource(blockBelow, belowState);
            if (!hasHeat && plugin.getHeatSourceConfig().isConductor(blockBelow, belowState)) {
                Block blockTwoBelow = world.getBlockAt(posKey.x(), posKey.y() - 2, posKey.z());
                hasHeat = plugin.getHeatSourceConfig().isHeatSource(blockTwoBelow);
            }
            heatSourceLastCheckTicks.put(activeBlock, currentTickForHeat);
        }

        entity.setHasHeatSource(hasHeat);
        effectManager.emit(world, posKey, entity, hasHeat, behavior, currentTickForHeat);

        boolean canCook = hasHeat && entity.canCook();
        CookingPotRecipe recipe = canCook ? entity.getCurrentRecipe() : null;
        if (plugin.isDebugEnabled(DebugCategory.COOKING_POT)) {
            plugin.getLogger().info(I18n.formatNamedArgs("console.debug.cooking_pot_tick",
                    "pos", posKey,
                    "has_heat", hasHeat,
                    "can_cook", canCook,
                    "recipe", recipe != null ? recipe.getId() : "null",
                    "progress", entity.getCookingProgress(),
                    "duration", entity.getCookingDuration(),
                    "inputs", entity.debugInputSummary()));
        }

        if (recipe != null) {
            if (entity.advanceCooking(recipe, elapsedTicks)) {
                Location blockLoc = ManagerSupport.toLocation(world, posKey);
                if (blockLoc == null) {
                    unregisterCookingPotBlock(activeBlock, world, posKey);
                    return;
                }
                if (entity.finishCooking(world, blockLoc)) {
                    // Keep the pot active after a successful cook so remaining ingredients can immediately
                    // start the next batch.
                    recipe = entity.getCurrentRecipe();
                }
            }
        } else if (entity.getCookingProgress() > 0) {
            entity.advanceCooking(null, elapsedTicks);
        }

        if (entity.getCookingProgress() > 0 && recipe != null) {
            if (shouldSuppressCookingPotProgressDisplay()) {
                progressDisplayLastUpdateTicks.remove(activeBlock);
                CookingPotBlockBehavior.removeProgressDisplay(world, posKey);
            } else if (shouldUpdateCookingPotProgressDisplay(activeBlock, currentTick)) {
                // Populate the recipe-name cache the progress display reads, but only when the
                // show-recipe-name option is enabled so it stays empty (and allocation-free) otherwise.
                if (plugin.isShowRecipeNameInProgressDisplay()) {
                    CookingPotBlockBehavior.setCookingRecipeItem(world, posKey, recipe.getResult());
                }
                CookingPotBlockBehavior.updateProgressDisplay(world, posKey, entity.getProgressPercent());
            }
        } else {
            progressDisplayLastUpdateTicks.remove(activeBlock);
            CookingPotBlockBehavior.removeProgressDisplay(world, posKey);
        }
        }
    }

    private void unregisterCookingPotBlock(ActiveBlock activeBlock, World world, BlockPosKey posKey) {
        progressDisplayLastUpdateTicks.remove(activeBlock);
        heatSourceLastCheckTicks.remove(activeBlock);
        markInactive(world, posKey, BlockType.COOKING_POT);
    }

    private boolean shouldSuppressCookingPotProgressDisplay() {
        return cookingPotProgressDisplayDisableAboveActivePots > 0
                && activeCookingPotCount > cookingPotProgressDisplayDisableAboveActivePots;
    }

    private boolean shouldUpdateCookingPotProgressDisplay(ActiveBlock activeBlock, long currentTick) {
        if (cookingPotProgressDisplayUpdateIntervalTicks <= TICK_INTERVAL) {
            return true;
        }

        Long lastUpdateTick = progressDisplayLastUpdateTicks.get(activeBlock);
        if (lastUpdateTick != null
                && currentTick - lastUpdateTick < cookingPotProgressDisplayUpdateIntervalTicks) {
            return false;
        }
        progressDisplayLastUpdateTicks.put(activeBlock, currentTick);
        return true;
    }

    public record PerformanceSnapshot(
            long samples,
            long totalNanos,
            long lastNanos,
            long maxNanos,
            long lastActiveBlocks,
            long lastProcessedBlocks,
            int currentActiveBlocks,
            int snapshotActiveBlocks,
            int pendingAdditions,
            int pendingRemovals,
            int tickBudget,
            int tickInterval,
            boolean statsEnabled,
            long[] historyNanos,
            Map<PerformanceMonitor.Hotspot, Long> blockNanos,
            Map<PerformanceMonitor.Feature, PerformanceMonitor.TimingSnapshot> features,
            long elapsedNanos,
            long omittedHotspotCalls
    ) {
        public double averageNanos() {
            return samples <= 0L ? 0.0D : (double) totalNanos / samples;
        }

        public State state() {
            if (statsEnabled) return State.RECORDING;
            return features.isEmpty() && samples == 0 && elapsedNanos == 0 ? State.IDLE : State.COMPLETE;
        }

        public Profile profile() {
            var dispatch = new PerformanceMonitor.TimingSnapshot(samples, totalNanos, lastNanos, maxNanos, historyNanos);
            Map<String, Timing> timings = new LinkedHashMap<>();
            features.entrySet().stream().filter(e -> e.getValue().calls() > 0)
                    .sorted(Comparator.<Map.Entry<PerformanceMonitor.Feature, PerformanceMonitor.TimingSnapshot>>
                            comparingLong(e -> e.getValue().totalNanos()).reversed()
                            .thenComparing(e -> e.getKey().id()))
                    .forEachOrdered(e -> timings.put(e.getKey().id(), e.getValue().summary()));
            var hottest = blockNanos.entrySet().stream()
                    .sorted(Map.Entry.<PerformanceMonitor.Hotspot, Long>comparingByValue().reversed())
                    .limit(5).map(e -> {
                        var pos = e.getKey().position();
                        return new Hotspot(e.getKey().worldId(), pos.x(), pos.y(), pos.z(), e.getValue());
                    }).toList();
            return new Profile(state(), elapsedNanos, dispatch.summary(), lastActiveBlocks, lastProcessedBlocks,
                    timings, hottest, omittedHotspotCalls);
        }
    }

    public enum BlockType {
        COOKING_POT
    }
    
    private record ActiveBlock(UUID worldId, World world, BlockPosKey posKey, BlockType type) {
        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (o == null || getClass() != o.getClass()) return false;
            ActiveBlock that = (ActiveBlock) o;
            return worldId.equals(that.worldId) && posKey.equals(that.posKey) && type == that.type;
        }

        @Override
        public int hashCode() {
            return 31 * (31 * worldId.hashCode() + posKey.hashCode()) + type.hashCode();
        }
    }
}
