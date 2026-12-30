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
        int receipt = source.indexOf("ItemDelivery.giveOrDropWithReceipt(bukkitPlayer,", clear);
        int restore = source.indexOf("blockEntity.setStoredItem(storedItem, world, posKey, facing, carved);", receipt);
        assertTrue(clear >= 0 && receipt > clear && restore > receipt);
        String guard = source.substring(receipt, restore);
        assertTrue(guard.contains("ItemDelivery.Outcome.UNKNOWN) return InteractionResult.SUCCESS_AND_CANCEL"));
        assertTrue(guard.contains("receipt == ItemDelivery.Outcome.REFUSED"));
        assertTrue(guard.contains("getBlockEntity(world, posKey) == blockEntity"));
        assertTrue(guard.contains("!blockEntity.isInventoryLocked()") && guard.contains("!blockEntity.hasItem()"));
        assertTrue(source.indexOf("StationDropRecovery.archiveDelivery(", restore) > restore);
    }

    @Test
    void heldContainerServingRestoresMealAndDoesNotConsumeContainerOnRefusal() throws IOException {
        String source = read("src/main/java/com/huidu/farmersdelight/block/behavior/CookingPotBlockBehavior.java");
        int reserve = source.indexOf("blockEntity.deliverHeldServingWithReceipt(heldItem,");
        int binding = source.indexOf("portion -> deliverWithContainer(player,", reserve);
        int refusal = source.indexOf("if (serving == null) return true;", binding);
        int save = source.indexOf("saveBlockEntityData(world, posKey);", refusal);
        int confirmed = source.indexOf("if (serving.confirmed())", save);
        int credit = source.indexOf("GameplayCounters.recordItem(", confirmed);
        int debitSlot = source.indexOf("inventory.setItem(slot, reserved);", refusal);
        int receipt = source.indexOf("receipt = ItemDelivery.giveOrDropWithReceipt(player, at, portion)", debitSlot);
        int refund = source.indexOf("inventory.setItem(slot, original);", receipt);
        assertTrue(reserve >= 0 && binding > reserve && refusal > binding && save > refusal
                && confirmed > save && credit > confirmed && debitSlot > credit
                && receipt > debitSlot && refund > receipt);
        assertTrue(source.substring(receipt, refund).contains("if (receipt == ItemDelivery.Outcome.REFUSED)"));
        String entity = read("src/main/java/com/huidu/farmersdelight/block/behavior/CookingPotBlockEntity.java");
        int deliver = entity.indexOf("delivery.apply(portion.clone())");
        int committed = entity.indexOf("if (receipt != Outcome.REFUSED)", deliver);
        int debit = entity.indexOf("removePortion(slot, portion.getAmount())", deliver);
        assertTrue(deliver >= 0 && committed > deliver && debit > committed);
    }

    @Test
    void stovePaysExperienceOnlyAfterAConfirmedWorldDrop() throws IOException {
        String source = read("src/main/java/com/huidu/farmersdelight/manager/StoveManager.java");
        int drop = source.indexOf("ItemDelivery.spawn(location.getWorld(),", source.indexOf("private void finishCooking"));
        int refused = source.indexOf("== ItemDelivery.Outcome.REFUSED", drop);
        int rollback = source.indexOf("throw new IllegalStateException", refused);
        int unknown = source.indexOf("== ItemDelivery.Outcome.UNKNOWN", rollback);
        int review = source.indexOf("ItemDelivery.archive(dropAt, ownerId, result)", unknown);
        int confirmed = source.indexOf("!= ItemDelivery.Outcome.ACCEPTED) return;", review);
        int experience = source.indexOf("new ProfessionCookingExperienceEvent(", drop);
        int count = source.indexOf("GameplayCounters.recordItem(ownerId,", drop);
        assertTrue(drop >= 0 && refused > drop && rollback > refused && unknown > rollback && review > unknown
                && confirmed > review && experience > confirmed && count > confirmed);
    }

    private static String read(String relative) throws IOException {
        return Files.readString(Path.of(relative));
    }
}
