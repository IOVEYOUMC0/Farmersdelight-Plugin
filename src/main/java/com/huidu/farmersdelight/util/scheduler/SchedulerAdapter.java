package com.huidu.farmersdelight.util.scheduler;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.util.ShutdownBudget;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class SchedulerAdapter implements RegionDispatcher {

    // Queued async work includes storage batches and datapack removal. A
    // server with more than this many tasks waiting has a disk problem rather than a burst, and holding the
    // rest would only delay the work while it keeps growing, so the pool refuses it and the caller decides.
    private static final int ASYNC_QUEUE_CAPACITY = 256;
    // One line per session: the first unattributable dispatch identifies the caller, and a caller in a loop must
    // not be able to flood the log.
    private static final AtomicBoolean UNATTRIBUTABLE_LOGGED = new AtomicBoolean();
    // One line per session for the null-entity refusal; a caller in a loop must not flood the log.
    private static final AtomicBoolean ENTITY_REFUSED_LOGGED = new AtomicBoolean();

    private final FarmersDelightPlugin plugin;
    private final boolean folia;
    private final ThreadPoolExecutor asyncExecutor;
    private final Set<PendingRegionTask> pendingRegionTasks = ConcurrentHashMap.newKeySet();
    private final Object delayedRegionTaskLock = new Object();
    private volatile boolean retiringRegionTasks;
    private final AsyncPoolMetrics asyncMetrics = new AsyncPoolMetrics();
    private final BlockedThreadDump stalledPoolDump;

    public SchedulerAdapter(FarmersDelightPlugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.folia = isClassPresent();
        this.stalledPoolDump = BlockedThreadDump.toLogger(plugin.getLogger());
        this.asyncExecutor = BoundedExecutor.create(
                Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors())),
                ASYNC_QUEUE_CAPACITY,
                new NamedThreadFactory()
        );
    }

    public boolean isFolia() {
        return folia;
    }

    public boolean isOwnedByCurrentRegion(Location location) {
        if (!folia || location == null || location.getWorld() == null) {
            return true;
        }
        return Bukkit.isOwnedByCurrentRegion(location);
    }

    /** True when the calling thread owns this entity's region; always true off Folia. */
    public boolean isOwnedByCurrentRegion(Entity entity) {
        if (!folia || entity == null) {
            return true;
        }
        return Bukkit.isOwnedByCurrentRegion(entity);
    }

    public void run(Runnable task) {
        if (folia) {
            FoliaTasks.globalExecute(plugin, task);
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    public void runAt(Location location, Runnable task) {
        World world = attributableWorld(location);
        if (world == null) {
            refusedUnattributable("runAt");
            return;
        }
        runAt(world, location.getBlockX() >> 4, location.getBlockZ() >> 4, task);
    }

    @Override
    public void runAt(World world, int chunkX, int chunkZ, Runnable task) {
        tryRunAt(world, chunkX, chunkZ, task);
    }

    /**
     * Runs the task on the owning region and reports whether the scheduler accepted it. A refused task never
     * runs, and neither does its retired callback, so a caller that counts outstanding work has to know.
     */
    public boolean tryRunAt(World world, int chunkX, int chunkZ, Runnable task) {
        if (world == null) {
            refusedUnattributable("tryRunAt");
            return false;
        }
        if (!folia) {
            run(task);
            return true;
        }
        return FoliaTasks.regionExecute(plugin, world, chunkX, chunkZ, task);
    }

    @Override
    public void runForEntity(Entity entity, Runnable task) {
        if (refusesEntityDispatch(folia, entity)) {
            refusedEntity();
            return;
        }
        if (!folia) {
            run(task);
            return;
        }
        FoliaTasks.entityRun(plugin, entity, task, null);
    }

    @Override
    public void runForEntity(Entity entity, Runnable task, Runnable retired) {
        if (refusesEntityDispatch(folia, entity)) {
            refusedEntity();
            runRetired(retired);
            return;
        }
        if (!folia) {
            if (Bukkit.isPrimaryThread()) task.run();
            else {
                try {
                    Bukkit.getScheduler().runTask(plugin, task);
                } catch (IllegalPluginAccessException | IllegalArgumentException failure) {
                    runRetired(retired);
                }
            }
            return;
        }
        FoliaTasks.entityRun(plugin, entity, task, retired);
    }

    public void cleanupForEntity(Entity entity, Runnable cleanup) {
        if (isOwnedByCurrentRegion(entity)) cleanup.run();
        else if (plugin.isEnabled()) runForEntity(entity, cleanup);
    }

    public PluginTask runLater(Runnable task, long delayTicks) {
        if (folia) {
            return FoliaTasks.globalRunLater(plugin, task, delayTicks);
        }
        return wrap(Bukkit.getScheduler().runTaskLater(plugin, task, Math.max(0L, delayTicks)));
    }

    public void runLaterAt(Location location, Runnable task, long delayTicks) {
        tryRunLaterAt(location, task, delayTicks, null);
    }

    /** Runs at a location and invokes retired if dispatch is refused or shutdown retires accepted work. */
    public boolean tryRunLaterAt(Location location, Runnable task, long delayTicks, Runnable retired) {
        if (task == null) {
            runRetired(retired);
            return false;
        }
        World world = attributableWorld(location);
        if (world == null) {
            refusedUnattributable("runLaterAt");
            runRetired(retired);
            return false;
        }
        if (retired == null) {
            return scheduleAt(location, world, task, delayTicks);
        }
        PendingRegionTask dispatch = new PendingRegionTask(task, () -> runRetired(retired),
                pendingRegionTasks::remove);
        try {
            synchronized (delayedRegionTaskLock) {
                if (!retiringRegionTasks) {
                    pendingRegionTasks.add(dispatch);
                    if (scheduleAt(location, world, dispatch, delayTicks)) {
                        return true;
                    }
                }
            }
        } catch (RuntimeException | LinkageError failure) {
            dispatch.retire();
            plugin.getLogger().log(java.util.logging.Level.WARNING,
                    "A delayed region task could not be scheduled", failure);
            return false;
        }
        dispatch.retire();
        return false;
    }

    private boolean scheduleAt(Location location, World world, Runnable task, long delayTicks) {
        if (!folia) {
            try {
                Bukkit.getScheduler().runTaskLater(plugin, task, Math.max(0L, delayTicks));
                return true;
            } catch (IllegalPluginAccessException | IllegalArgumentException failure) {
                FoliaTasks.refused(plugin, failure);
                return false;
            }
        }
        return FoliaTasks.regionRunLater(plugin, world,
                location.getBlockX() >> 4, location.getBlockZ() >> 4, task, delayTicks);
    }

    private void runRetired(Runnable retired) {
        if (retired == null) {
            return;
        }
        try {
            retired.run();
        } catch (RuntimeException | LinkageError failure) {
            plugin.getLogger().log(java.util.logging.Level.WARNING,
                    "A delayed region task retirement callback failed", failure);
        }
    }

    public void runLaterForEntity(Entity entity, Runnable task, long delayTicks) {
        runLaterForEntity(entity, task, delayTicks, null);
    }

    public void runLaterForEntity(Entity entity, Runnable task, long delayTicks, Runnable retired) {
        if (refusesEntityDispatch(folia, entity)) {
            refusedEntity();
            runRetired(retired);
            return;
        }
        if (!folia) {
            try {
                runLater(task, delayTicks);
            } catch (IllegalPluginAccessException | IllegalArgumentException failure) {
                if (retired == null) throw failure;
                runRetired(retired);
            }
            return;
        }
        FoliaTasks.entityRunLater(plugin, entity, task, delayTicks, retired);
    }

    public PluginTask runRepeating(Runnable task, long delayTicks, long periodTicks) {
        if (folia) {
            return FoliaTasks.globalRunRepeating(plugin, task, delayTicks, periodTicks);
        }
        return wrap(Bukkit.getScheduler().runTaskTimer(
                plugin,
                task,
                Math.max(1L, delayTicks),
                Math.max(1L, periodTicks)
        ));
    }

    /**
     * Runs the task on the async pool, tolerating a full queue.
     *
     * @return false when the task was refused and therefore never ran
     */
    public boolean tryRunAsync(Runnable task) {
        return asyncMetrics.trySubmit(asyncExecutor, task);
    }

    /** One reading of the async pool's counters, for the runtime statistics screen. */
    public AsyncSnapshot asyncSnapshot() {
        return asyncMetrics.snapshot(asyncExecutor);
    }

    public void shutdown() {
        shutdown(null);
    }

    /**
     * Drains the async pool. With a budget the wait is whatever the shutdown has left; without one it
     * falls back to a fixed ten seconds. A ten-second wait per component is exactly how a shutdown ends
     * up taking a minute, so callers inside a shutdown sequence should pass the shared budget.
     */
    public void shutdown(ShutdownBudget budget) {
        List<PendingRegionTask> retiring;
        synchronized (delayedRegionTaskLock) {
            retiringRegionTasks = true;
            retiring = List.copyOf(pendingRegionTasks);
        }
        retirePendingRegionTasks(retiring);
        if (budget != null) {
            budget.awaitTermination("farmersdelight async pool", asyncExecutor);
            asyncMetrics.accountTerminated(asyncExecutor);
            return;
        }
        asyncExecutor.shutdown();
        try {
            if (!asyncExecutor.awaitTermination(10, TimeUnit.SECONDS)) {
                // Recorded before the force-cancel below, while the stuck work is still on its stack.
                stalledPoolDump.report("async pool did not drain within 10 seconds");
                asyncMetrics.forcedShutdown(asyncExecutor);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            asyncMetrics.forcedShutdown(asyncExecutor);
        }
    }

    static void retirePendingRegionTasks(Iterable<PendingRegionTask> pending) {
        for (PendingRegionTask task : pending) {
            task.retire();
        }
    }

    private static PluginTask wrap(BukkitTask task) {
        return new PluginTask() {
            @Override
            public void cancel() {
                task.cancel();
            }

            @Override
            public boolean isCancelled() {
                return task.isCancelled();
            }
        };
    }

    static PluginTask wrap(ScheduledTask task) {
        if (task == null) return PluginTask.NOOP;
        return new PluginTask() {
            @Override
            public void cancel() { task.cancel(); }

            @Override
            public boolean isCancelled() { return task.isCancelled(); }
        };
    }

    private static boolean isClassPresent() {
        String className = "io.papermc.paper.threadedregions.RegionizedServer";
        ClassLoader[] loaders = {
                SchedulerAdapter.class.getClassLoader(),
                Thread.currentThread().getContextClassLoader(),
                Bukkit.getServer() == null ? null : Bukkit.getServer().getClass().getClassLoader(),
                ClassLoader.getSystemClassLoader()
        };
        for (ClassLoader loader : loaders) {
            try {
                Class.forName(className, false, loader);
                return true;
            } catch (ClassNotFoundException | LinkageError ignored) {
                // Try the next loader; plugin and server classes may use different class loaders.
            }
        }
        return false;
    }

    /**
     * The world a location dispatch targets, or null when the location cannot be attributed to any region: no
     * world set, or the weakly referenced world was collected after an unload. Such a dispatch is dropped; running
     * it on the global scheduler would execute it on a thread that does not own the location.
     */
    static World attributableWorld(Location location) {
        if (location == null) {
            return null;
        }
        try {
            return location.getWorld();
        } catch (RuntimeException unloaded) {
            // Location.getWorld() throws IllegalArgumentException once its weak world reference was collected.
            return null;
        }
    }

    private void refusedUnattributable(String operation) {
        if (UNATTRIBUTABLE_LOGGED.compareAndSet(false, true)) {
            plugin.getLogger().fine("Dropped a " + operation + " task because its location has no attributable"
                    + " world; an unattributable dispatch is never run on the global scheduler.");
        }
    }

    /**
     * On Folia a null entity has no owning region; running its task on the global scheduler would touch state
     * that no thread necessarily owns. Off Folia main-thread dispatch stays available.
     */
    static boolean refusesEntityDispatch(boolean folia, Entity entity) {
        return folia && entity == null;
    }

    private void refusedEntity() {
        if (ENTITY_REFUSED_LOGGED.compareAndSet(false, true)) {
            plugin.getLogger().fine("Dropped an entity task because the entity was null; a null entity cannot"
                    + " be attributed to a region, so it is never run on the global scheduler.");
        }
    }

    private static final class NamedThreadFactory implements ThreadFactory {
        private final AtomicInteger counter = new AtomicInteger();

        @Override
        public @NotNull Thread newThread(@NotNull Runnable runnable) {
            Thread thread = new Thread(runnable, "farmersdelight-worker-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        }
    }

    private static final class FoliaTasks {
        // A refusal is expected while the plugin is shutting down (Folia sets isEnabled(false) before
        // onDisable, and its schedulers then refuse every task). Report the first one instead of handing a
        // stack trace to every caller on the way down.
        private static final AtomicBoolean REFUSAL_LOGGED = new AtomicBoolean();

        private FoliaTasks() { }

        private static void refused(FarmersDelightPlugin plugin, RuntimeException failure) {
            if (REFUSAL_LOGGED.compareAndSet(false, true)) {
                plugin.getLogger().fine(
                        "Dropped a scheduled task because the plugin is disabled or the scheduler halted: "
                                + failure.getMessage());
            }
        }

        private static void globalExecute(FarmersDelightPlugin plugin, Runnable task) {
            try {
                Bukkit.getGlobalRegionScheduler().execute(plugin, task);
            } catch (IllegalPluginAccessException | IllegalArgumentException failure) {
                refused(plugin, failure);
            }
        }

        private static boolean regionExecute(FarmersDelightPlugin plugin, World world, int chunkX, int chunkZ, Runnable task) {
            try {
                Bukkit.getRegionScheduler().execute(plugin, world, chunkX, chunkZ, task);
                return true;
            } catch (IllegalPluginAccessException | IllegalArgumentException failure) {
                refused(plugin, failure);
                return false;
            }
        }

        private static PluginTask globalRunLater(FarmersDelightPlugin plugin, Runnable task, long delayTicks) {
            try {
                var scheduler = Bukkit.getGlobalRegionScheduler();
                return wrap(delayTicks <= 0L ? scheduler.run(plugin, ignored -> task.run())
                        : scheduler.runDelayed(plugin, ignored -> task.run(), delayTicks));
            } catch (IllegalPluginAccessException | IllegalArgumentException failure) {
                refused(plugin, failure);
                return PluginTask.NOOP;
            }
        }

        private static boolean regionRunLater(FarmersDelightPlugin plugin, World world, int chunkX, int chunkZ,
                                              Runnable task, long delayTicks) {
            try {
                var scheduler = Bukkit.getRegionScheduler();
                if (delayTicks <= 0L) scheduler.run(plugin, world, chunkX, chunkZ, ignored -> task.run());
                else scheduler.runDelayed(plugin, world, chunkX, chunkZ, ignored -> task.run(), delayTicks);
                return true;
            } catch (IllegalPluginAccessException | IllegalArgumentException failure) {
                refused(plugin, failure);
                return false;
            }
        }

        private static PluginTask globalRunRepeating(FarmersDelightPlugin plugin, Runnable task, long delayTicks, long periodTicks) {
            try {
                return wrap(Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, ignored -> task.run(),
                        Math.max(1L, delayTicks), Math.max(1L, periodTicks)));
            } catch (IllegalPluginAccessException | IllegalArgumentException failure) {
                refused(plugin, failure);
                return PluginTask.NOOP;
            }
        }

        private static void entityRun(FarmersDelightPlugin plugin, Entity entity, Runnable task, Runnable retired) {
            entityRunLater(plugin, entity, task, 0L, retired);
        }

        private static void entityRunLater(FarmersDelightPlugin plugin, Entity entity, Runnable task,
                                           long delayTicks, Runnable retired) {
            ScheduledTask scheduled;
            try {
                var scheduler = entity.getScheduler();
                scheduled = delayTicks <= 0L ? scheduler.run(plugin, ignored -> task.run(), retired)
                        : scheduler.runDelayed(plugin, ignored -> task.run(), retired, delayTicks);
            } catch (IllegalPluginAccessException | IllegalArgumentException failure) {
                refused(plugin, failure);
                scheduled = null;
            }
            if (scheduled == null && retired != null) retired.run();
        }
    }
}
