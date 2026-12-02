package com.huidu.farmersdelight;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class PluginConfigAccessConcurrencyTest {

    @Test
    void lazyCookingPotGuiConfigIsPublishedOnce() throws Exception {
        PluginConfigAccess access = new PluginConfigAccess(null);
        int threads = 8;
        CyclicBarrier start = new CyclicBarrier(threads);
        List<Object> results = new ArrayList<>();
        List<Thread> workers = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            Thread worker = new Thread(() -> {
                try {
                    start.await();
                } catch (Exception ignored) {
                    // A broken barrier only means this worker did not join the start line.
                }
                Object value = access.cookingPotGui();
                synchronized (results) {
                    results.add(value);
                }
            });
            workers.add(worker);
            worker.start();
        }
        for (Thread worker : workers) {
            worker.join();
        }
        assertEquals(threads, results.size());
        for (Object value : results) {
            assertSame(results.get(0), value);
        }
    }
}
