package com.huidu.farmersdelight.block.behavior;

import com.huidu.farmersdelight.statistics.GameplayCounterFixture;
import com.huidu.farmersdelight.util.BlockPosKey;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Item;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;
import com.huidu.farmersdelight.api.content.ContentId;
import com.huidu.farmersdelight.api.rule.RecipeCondition;
import com.huidu.farmersdelight.api.rule.RecipeConditions;
import com.huidu.farmersdelight.api.rule.RecipeContext;
import com.huidu.farmersdelight.api.util.ItemDelivery.Outcome;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CuttingBoardDropReceiptTest {
    @Test
    void dispenserHonorsScopedConditionsAndFailsClosed() {
        var pos = new BlockPosKey(1, 64, 2);
        var input = new CookingPotConcurrencyTest.StubStack(1);
        var key = ContentId.of("test", "board");
        RecipeCondition rule = new RecipeCondition() {
            public ContentId id() { return key; }
            public boolean appliesTo(String type, String id) {
                return "cutting_board".equals(type) && !"other".equals(id);
            }
            public boolean test(RecipeContext ctx) {
                assertEquals(null, ctx.player());
                assertEquals(64, ctx.station().getBlockY());
                assertEquals(1, ctx.inputs().getFirst().getAmount());
                if ("throw".equals(ctx.recipeId())) throw new IllegalStateException();
                return "allow".equals(ctx.recipeId());
            }
        };
        assertEquals(true, RecipeConditions.register(rule));
        try {
            for (String id : List.of("allow", "deny", "other", "throw")) {
                assertEquals(id.equals("allow") || id.equals("other"),
                        CuttingBoardCutter.permitted(null, null, pos, input, input, id));
            }
        } finally {
            RecipeConditions.unregister(key);
        }
    }

    @Test
    void reentrantAcquisitionAndRefundOfAmbiguousOrPartialDropsAreForbidden() {
        var entity = new CuttingBoardBlockEntity(null, new BlockPosKey(0, 64, 0), null);
        synchronized (entity) {
            assertEquals(true, entity.beginCut());
            synchronized (entity) {
                assertEquals(false, entity.beginCut());
            }
            entity.endCut();
            assertEquals(true, entity.beginCut());
            entity.endCut();
        }
        for (Outcome outcome : Outcome.values()) {
            var drops = new CuttingBoardCutter.Drops();
            assertEquals(false, drops.refundable());
            drops.record(new CookingPotConcurrencyTest.StubStack(2), Outcome.REFUSED);
            assertEquals(true, drops.refundable());
            drops.record(new CookingPotConcurrencyTest.StubStack(1), outcome);
            assertEquals(outcome == Outcome.REFUSED, drops.refundable());
            assertEquals(outcome == Outcome.ACCEPTED ? 1 : 2, drops.review.size());
        }
    }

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
                                case "getItemStack" -> args[1];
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
