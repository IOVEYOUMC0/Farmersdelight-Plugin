package com.huidu.farmersdelight.api.util;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

class StationDeliveryReceiptContractTest {

    @Test
    void cuttingBoardRestoresItsSourceWhenDeliveryIsRefused() throws IOException {
        String source = read("src/main/java/com/huidu/farmersdelight/block/behavior/CuttingBoardBlockBehavior.java");
        int clear = source.indexOf("blockEntity.clearItem();");
        int receipt = source.indexOf("ItemDelivery.tryGiveOrDrop(bukkitPlayer,", clear);
        int restore = source.indexOf("blockEntity.setStoredItem(storedItem, world, posKey, facing, carved);", receipt);
        assertTrue(clear >= 0 && receipt > clear && restore > receipt);
    }

    @Test
    void heldContainerServingRestoresMealAndDoesNotConsumeContainerOnRefusal() throws IOException {
        String source = read("src/main/java/com/huidu/farmersdelight/block/behavior/CookingPotBlockBehavior.java");
        int receipt = source.indexOf("ItemDelivery.tryGiveOrDrop(player, posKey.toLocation(world).add(0.5, 0.7, 0.5), meal)");
        int refusal = source.indexOf("restoreHeldContainerMealAfterFailedDelivery(taken)", receipt);
        int consumeContainer = source.indexOf("heldItem.setAmount(heldItem.getAmount() - 1);", receipt);
        assertTrue(receipt >= 0 && refusal > receipt && consumeContainer > refusal);
    }

    @Test
    void stovePaysExperienceOnlyAfterAConfirmedWorldDrop() throws IOException {
        String source = read("src/main/java/com/huidu/farmersdelight/manager/StoveManager.java");
        int drop = source.indexOf("ItemDelivery.tryDrop(location.getWorld(),", source.indexOf("private void finishCooking"));
        int experience = source.indexOf("new ProfessionCookingExperienceEvent(", drop);
        assertTrue(drop >= 0 && experience > drop);
        assertTrue(source.substring(drop, experience).contains("throw new IllegalStateException"));
    }

    private static String read(String relative) throws IOException {
        return Files.readString(Path.of(relative));
    }
}
