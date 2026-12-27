package com.huidu.farmersdelight.recipe;

import org.junit.jupiter.api.Test;
import com.huidu.farmersdelight.util.scheduler.PluginTask;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An addon unregisters its recipes while it disables, which schedules a one-tick republish. On a normal stop
 * CraftEngine is disabled first, so that deferred pass would run against an empty item registry and report every
 * result item and tag ingredient as invalid. The republish must check the shutdown state before loading.
 */
class RecipeRepublishShutdownTest {

    private static final Path[] MANAGERS = {
            Path.of("src", "main", "java", "com", "huidu", "farmersdelight", "recipe",
                    "CookingPotRecipeManager.java"),
            Path.of("src", "main", "java", "com", "huidu", "farmersdelight", "recipe",
                    "CuttingBoardRecipeManager.java"),
    };

    @Test
    void theDeferredRepublishSkipsShutdown() throws IOException {
        for (Path manager : MANAGERS) {
            String flat = Files.readString(manager).replaceAll("\\s+", " ");
            assertTrue(flat.contains("new ExternalRecipeRepublisher(plugin, this::loadRecipes)"),
                    manager.getFileName() + " must keep its deferred republish");
            assertEquals(3, flat.split("externalRepublish\\.request\\(\\);", -1).length - 1,
                    manager.getFileName() + " must enqueue both registration paths and unregister");
        }
        String body = Files.readString(MANAGERS[0].resolveSibling("ExternalRecipeRepublisher.java"));
        assertTrue(body.contains("plugin.scheduler().runLater(task, 1L)"));
        assertTrue(body.contains("() -> ShutdownGate.isClosing(plugin)"));
        int guard = body.indexOf("if (closing.getAsBoolean()) return;");
        assertTrue(guard >= 0 && body.indexOf("load.run()") > guard,
                "the scheduled task must check shutdown before loading");
        var tasks = new ArrayDeque<Runnable>();
        var closing = new AtomicBoolean();
        var calls = new ArrayList<String>();
        var publisher = new ExternalRecipeRepublisher(task -> {
            tasks.add(task);
            return ACCEPTED;
        }, closing::get, () -> calls.add("load"), () -> calls.add("summary"));
        publisher.request();
        closing.set(true);
        tasks.remove().run();
        assertTrue(calls.isEmpty());
        closing.set(false);
        publisher.request();
        tasks.remove().run();
        assertEquals(List.of("load", "summary"), calls);
    }

    private static final PluginTask ACCEPTED = new PluginTask() {
        public void cancel() {}
        public boolean isCancelled() { return false; }
    };

    @Test
    void simultaneousRequestsCoalesceAndChangesDuringLoadScheduleAnotherBatch() {
        var tasks = new java.util.concurrent.ConcurrentLinkedQueue<Runnable>();
        var loads = new AtomicInteger();
        var summaries = new AtomicInteger();
        var owner = new java.util.concurrent.atomic.AtomicReference<ExternalRecipeRepublisher>();
        var publisher = new ExternalRecipeRepublisher(task -> {
            tasks.add(task);
            return ACCEPTED;
        }, () -> false, () -> {
            if (loads.incrementAndGet() == 1) owner.get().request();
        }, summaries::incrementAndGet);
        owner.set(publisher);
        java.util.stream.IntStream.range(0, 256).parallel().forEach(i -> publisher.request());
        assertEquals(1, tasks.size());
        tasks.remove().run();
        assertEquals(1, tasks.size());
        tasks.remove().run();
        assertEquals(2, loads.get());
        assertEquals(2, summaries.get());
        assertTrue(tasks.isEmpty());
    }

    @Test
    void schedulingRefusalAndExceptionAllowANewRequest() {
        var attempts = new AtomicInteger();
        var tasks = new ArrayDeque<Runnable>();
        var loads = new AtomicInteger();
        var publisher = new ExternalRecipeRepublisher(task -> switch (attempts.incrementAndGet()) {
            case 1 -> PluginTask.NOOP;
            case 2 -> throw new IllegalStateException("not scheduled");
            default -> {
                tasks.add(task);
                yield ACCEPTED;
            }
        }, () -> false, loads::incrementAndGet, () -> {});
        publisher.request();
        assertThrows(IllegalStateException.class, publisher::request);
        publisher.request();
        assertEquals(1, tasks.size());
        tasks.remove().run();
        assertEquals(1, loads.get());
    }

    @Test
    void theCraftEngineReloadHandlerSkipsShutdown() throws IOException {
        String flat = Files.readString(Path.of("src", "main", "java", "com", "huidu", "farmersdelight",
                "FarmersDelightPlugin.java")).replaceAll("\\s+", " ");
        int handler = flat.indexOf("public void onCraftEngineReload(CraftEngineReloadEvent event)");
        assertTrue(handler >= 0, "the handler must exist");
        String body = flat.substring(handler, Math.min(flat.length(), handler + 1500));
        int guard = body.indexOf("ShutdownGate.isClosing(this)");
        int work = body.indexOf("queueReloadProcessing()");
        assertTrue(guard >= 0, "a CraftEngine disable also fires the reload event");
        assertTrue(work > guard, "the shutdown check must come before the queued reload work");
    }
}
