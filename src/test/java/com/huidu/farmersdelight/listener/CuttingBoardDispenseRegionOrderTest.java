package com.huidu.farmersdelight.listener;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

class CuttingBoardDispenseRegionOrderTest {
    @Test
    void cancelsKnifeDispenseAndChecksOwnershipBeforeBoardStateOrInventoryWrites() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/huidu/farmersdelight/listener/CuttingBoardDispenseListener.java"));
        int cancelled = source.indexOf("event.setCancelled(true)");
        int ownership = source.indexOf("!plugin.scheduler().isOwnedByCurrentRegion(target.getLocation())");
        int blockState = source.indexOf("CuttingBoardBlockBehavior.isCuttingBoardBlock(world, boardPos)");
        int mutation = source.indexOf("behavior.tryDispenserCut(");
        assertTrue(cancelled >= 0 && ownership > cancelled && blockState > ownership && mutation > blockState);
        assertTrue(source.substring(ownership, blockState).contains("return;"));
    }
}
