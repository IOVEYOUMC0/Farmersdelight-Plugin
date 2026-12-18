package com.huidu.farmersdelight.compat;

import com.huidu.farmersdelight.api.event.FarmersDelightRecipeDiscoveryEvent;
import com.huidu.farmersdelight.api.statistics.FarmersDelightStatistics;
import com.huidu.farmersdelight.statistics.GameplayCounterFixture;
import com.huidu.farmersdelight.statistics.StatisticsListener;
import org.bukkit.OfflinePlayer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static com.huidu.farmersdelight.compat.StatisticsPlaceholders.resolve;
import static org.junit.jupiter.api.Assertions.*;

class StatisticsPlaceholdersTest {
    @Test
    void coldUnknownAndDisabledAreDistinctFromZero(@TempDir Path folder) {
        UUID id = UUID.randomUUID();
        var player = (OfflinePlayer) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{OfflinePlayer.class},
                (proxy, method, args) -> {
                    assertEquals("getUniqueId", method.getName());
                    return id;
                });
        assertEquals("0", resolve(null, "stats_enabled"));
        assertEquals("-", resolve(player, "stats_player_food_consumed"));
        try (var counters = new GameplayCounterFixture(folder)) {
            var api = FarmersDelightStatistics.get();
            assertEquals("1", resolve(null, "stats_enabled"));
            assertEquals("-", resolve(player, "stats_player_food_consumed"));
            api.getAsync(id, "farmersdelight:food_consumed").join();
            assertEquals("1", resolve(null, "stats_ready"));
            assertEquals("0", resolve(player, "stats_player_food_consumed"));
            assertEquals("-", resolve(null, "stats_player_food_consumed"));
            assertEquals("-", resolve(player, "stats_player_cooking_pot"));
            assertEquals("-", resolve(player, "stats_player_bad:key"));
            assertEquals("-", resolve(player, "stats_player_food_consumed|"));
            assertEquals("-", resolve(player, "stats_global_food_consumed|a|b"));
            assertNull(resolve(player, "stats_other"));
            new StatisticsListener().onDiscovery(new FarmersDelightRecipeDiscoveryEvent(id, "cutting_board", "salad",
                    FarmersDelightRecipeDiscoveryEvent.Action.UNLOCK, FarmersDelightRecipeDiscoveryEvent.Source.OBTAIN));
            api.getGlobalAsync("farmersdelight:recipes_unlocked", "cutting_board").join();
            api.getAsync(id, "farmersdelight:recipes_unlocked").join();
            assertEquals("1", resolve(null, "stats_global_farmersdelight:recipes_unlocked|cutting_board"));
            assertEquals("1", resolve(player, "stats_player_recipes_unlocked"));
        }
        assertEquals("0", resolve(null, "stats_ready"));
    }

    @Test
    void rankingWarmsWithoutPlayerLookupAndBatchValidatesEntireScope(@TempDir Path folder) {
        var id = UUID.randomUUID();
        var api = FarmersDelightStatistics.get();
        String key = "farmersdelight:recipes_unlocked";
        String global = "farmersdelight:cooking_pot";
        String first = "stats_top_1_value_recipes_unlocked|cutting_board";
        assertEquals("-", resolve(null, first));
        try (var counters = new GameplayCounterFixture(folder)) {
            new StatisticsListener().onDiscovery(new FarmersDelightRecipeDiscoveryEvent(id, "cutting_board", "salad",
                    FarmersDelightRecipeDiscoveryEvent.Action.UNLOCK, FarmersDelightRecipeDiscoveryEvent.Source.OBTAIN));
            assertEquals("-", resolve(null, first));
            api.top(key, "cutting_board", 1).join();
            assertEquals("1", resolve(null, first));
            assertEquals("-", resolve(null, first.replace("_value_", "_name_")));
            counters.join(id, "Baker");
            assertEquals("Baker", resolve(null, first.replace("_value_", "_name_")));
            for (String invalid : List.of("0_value", "101_value", "2_value", "x_name", "1_uuid", "1_", "-1_name")) {
                assertEquals("-", resolve(null, first.replace("1_value", invalid)));
            }
            assertEquals("-", resolve(null, "stats_top_1_value_cooking_pot"));
            assertEquals("-", resolve(null, first + "|bad"));
            assertEquals(1L, api.getManyAsync(id, List.of(key, key)).join().get(key));
            assertEquals(List.of(key, global), List.copyOf(api.getGlobalManyAsync(List.of(key, global, key)).join().keySet()));
            assertTrue(api.getManyAsync(id, List.of(key, global)).isCompletedExceptionally());
            assertTrue(api.getGlobalManyAsync(List.of(key, "bad:key")).isCompletedExceptionally());
            assertTrue(api.getManyAsync(id, java.util.Collections.nCopies(65, key)).isCompletedExceptionally());
        }
        assertTrue(api.getManyAsync(id, List.of(key)).isCompletedExceptionally());
    }
}
