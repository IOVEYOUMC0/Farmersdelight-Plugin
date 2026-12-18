package com.huidu.farmersdelight.statistics;

import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/** Scope real counters to one interaction test, including failure and assertion paths. */
public final class GameplayCounterFixture implements AutoCloseable {
    private final StatisticsService service;

    public GameplayCounterFixture(Path directory) {
        service = new StatisticsService(directory.resolve("counters.db"), 60, Logger.getAnonymousLogger());
        GameplayCounters.configure(service);
    }

    public void join(UUID id, String name) {
        service.rememberName(id, name);
    }

    public long count(UUID player, String key) throws Exception {
        return service.getAsync(player, key, "").get(10, TimeUnit.SECONDS);
    }

    @Override
    public void close() {
        GameplayCounters.configure(null);
        service.close();
    }
}
