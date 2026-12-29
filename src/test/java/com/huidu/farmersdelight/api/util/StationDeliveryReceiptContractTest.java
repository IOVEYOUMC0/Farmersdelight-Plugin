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
        String guard = source.substring(receipt, restore);
        assertTrue(guard.contains("getBlockEntity(world, posKey) == blockEntity"));
        assertTrue(guard.contains("!blockEntity.isInventoryLocked()") && guard.contains("!blockEntity.hasItem()"));
        assertTrue(source.indexOf("StationDropRecovery.archiveDelivery(", restore) > restore);
    }

    @Test
    void heldContainerServingRestoresMealAndDoesNotConsumeContainerOnRefusal() throws IOException {
        String source = read("src/main/java/com/huidu/farmersdelight/block/behavior/CookingPotBlockBehavior.java");
        int reserve = source.indexOf("blockEntity.deliverHeldServing(heldItem,");
        int binding = source.indexOf("portion -> deliverWithContainer(player,", reserve);
        int refusal = source.indexOf("if (meal == null) return true;", binding);
        int debitSlot = source.indexOf("inventory.setItem(slot, reserved);", refusal);
        int receipt = source.indexOf("paid = ItemDelivery.tryGiveOrDrop(player, at, portion)", debitSlot);
        int refund = source.indexOf("inventory.setItem(slot, original);", receipt);
        assertTrue(reserve >= 0 && binding > reserve && refusal > binding && debitSlot > refusal
                && receipt > debitSlot && refund > receipt);
        assertTrue(source.substring(receipt, refund).contains("if (!paid)"));
        String entity = read("src/main/java/com/huidu/farmersdelight/block/behavior/CookingPotBlockEntity.java");
        int deliver = entity.indexOf("delivered = delivery.test(portion.clone())");
        int confirmed = entity.indexOf("if (delivered)", deliver);
        int debit = entity.indexOf("removePortion(slot, portion.getAmount())", deliver);
        assertTrue(deliver >= 0 && confirmed > deliver && debit > confirmed);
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
