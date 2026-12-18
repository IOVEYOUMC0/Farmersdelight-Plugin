package com.huidu.farmersdelight.block.behavior;

import com.huidu.farmersdelight.statistics.GameplayCounterFixture;
import com.huidu.farmersdelight.util.BlockPosKey;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Item;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CuttingBoardDropReceiptTest {
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3})
    void allStacksMustSpawnButARejectionDoesNotSkipLaterDrops(int refused, @TempDir Path directory) {
        List<Integer> attempts = new ArrayList<>();
        var world = (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class},
                (self, method, args) -> {
                    if (!method.getName().equals("dropItem")) throw new AssertionError(method.getName());
                    attempts.add(((ItemStack) args[1]).getAmount());
                    boolean valid = attempts.size() != refused;
                    return Proxy.newProxyInstance(Item.class.getClassLoader(), new Class<?>[]{Item.class},
                            (item, operation, arguments) -> switch (operation.getName()) {
                                case "isValid" -> valid;
                                case "setVelocity" -> null;
                                default -> throw new AssertionError(operation.getName());
                            });
                });
        try (var ignored = new GameplayCounterFixture(directory)) {
            var board = new CuttingBoardCutter(null);
            boolean delivered = board.spawnItemEntity(world, new BlockPosKey(0, 64, 0),
                    new CookingPotConcurrencyTest.StubStack(130), BlockFace.NORTH);
            assertEquals(refused == 0, delivered);
            assertEquals(List.of(64, 64, 2), attempts);
        }
    }
}
