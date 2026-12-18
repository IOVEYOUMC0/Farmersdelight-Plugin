package com.huidu.farmersdelight.block.behavior;

import com.huidu.farmersdelight.gui.CookingPotOutputTaker;
import com.huidu.farmersdelight.statistics.GameplayCounterFixture;
import com.huidu.farmersdelight.util.BlockPosKey;
import org.bukkit.entity.Player;
import org.bukkit.Material;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.UUID;
import java.util.function.Supplier;

import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CookingPotExperienceSettlementTest {
    private Field blockType;
    private Object originalBlockType;

    @BeforeEach
    void installMaterialFixture() throws Exception {
        blockType = Material.class.getDeclaredField("blockType");
        blockType.setAccessible(true);
        originalBlockType = blockType.get(Material.STONE);
        blockType.set(Material.STONE, (Supplier<Object>) () -> null);
    }

    @AfterEach
    void restoreMaterialFixture() throws Exception {
        blockType.set(Material.STONE, originalBlockType);
    }

    @Test
    void failedTakeDoesNotDrainTheLedgerAndSuccessfulTakesCreditItOnce() throws Exception {
        RewardPot pot = new RewardPot();
        ledger(pot).put("rice", 4);
        assertNull(pot.takeOutputSlotPortionForDelivery(null, 8, 1));
        assertNull(pot.takeOutputSlotPortionForDelivery(null, -1, 1));
        assertEquals(4, ledger(pot).get("rice"));
        pot.setInventorySlotInternal(8, new CookingPotConcurrencyTest.StubStack(2));
        assertNotNull(pot.takeOutputSlotPortionForDelivery(null, 8, 1));
        assertEquals(2.0, pot.experience);
        assertNotNull(pot.takeOutputSlotPortionForDelivery(null, 8, 1));
        assertEquals(2.0, pot.experience);
        assertEquals(2, pot.rewardCalls);
        assertTrue(ledger(pot).isEmpty());
    }

    @Test
    void automationDoesNotConsumeThePlayersAccumulatedReward() throws Exception {
        RewardPot pot = new RewardPot();
        ledger(pot).put("rice", 4);
        pot.setInventorySlotInternal(8, new CookingPotConcurrencyTest.StubStack(2));
        assertNotNull(pot.takeOutputSlotPortionForDelivery(8, 1));
        assertEquals(4, ledger(pot).get("rice"));
        assertNotNull(pot.takeMealWithExperience(null));
        assertEquals(2.0, pot.experience);
    }

    @Test
    void refusedFullOutputDoesNotConsumeAPendingMealOrItsBowl() {
        RewardPot pot = new RewardPot();
        pot.setInventorySlotInternal(8, new CookingPotConcurrencyTest.StubStack(64));
        pot.setInventorySlotInternal(6, new CookingPotConcurrencyTest.StubStack(3));
        pot.setInventorySlot(7, new CookingPotConcurrencyTest.StubStack(3));
        pot.setMealContainer(new CookingPotConcurrencyTest.StubStack(1));

        var taken = pot.takeOutputSlotPortionForDelivery(8, 1);
        assertNotNull(taken);
        assertTrue(pot.restoreOutputAfterFailedDelivery(8, taken.item()));
        assertEquals(64, pot.getInventorySlot(8).getAmount());
        assertEquals(3, pot.getInventorySlot(6).getAmount());
        assertEquals(3, pot.getInventorySlot(7).getAmount());
        assertEquals(0, pot.rewardCalls);
    }

    @Test
    void outputCommitRefillsOnlyAfterAReceiptAndChargesOneBowlPerPortion() throws Exception {
        var pot = new RewardPot();
        pot.setInventorySlotInternal(8, new CookingPotConcurrencyTest.StubStack(64));
        pot.setInventorySlotInternal(6, new CookingPotConcurrencyTest.StubStack(3));
        pot.setInventorySlot(7, new CookingPotConcurrencyTest.StubStack(3));
        pot.setMealContainer(new CookingPotConcurrencyTest.StubStack(1));
        ledger(pot).put("rice", 4);
        assertNull(pot.deliverOutput(8, 2, meal -> {
            pot.tryMovePendingToOutput();
            assertEquals(64, pot.getInventorySlot(8).getAmount());
            return false;
        }));
        assertEquals(3, pot.getInventorySlot(6).getAmount());
        assertEquals(3, pot.getInventorySlot(7).getAmount());
        assertEquals(4, ledger(pot).get("rice"));
        assertEquals(2, pot.deliverOutput(8, 2, meal -> true).getAmount());
        assertEquals(64, pot.getInventorySlot(8).getAmount());
        assertEquals(1, pot.getInventorySlot(6).getAmount());
        assertEquals(1, pot.getInventorySlot(7).getAmount());
    }

    @Test
    void shiftClickCreditsTheLedgerOnlyAfterTheInventoryAcceptsTheMeal(@TempDir Path directory) throws Exception {
        RewardPot pot = new RewardPot();
        ledger(pot).put("rice", 4);
        pot.setInventorySlotInternal(8, new CookingPotConcurrencyTest.StubStack(2));
        var taker = new CookingPotOutputTaker(pot, Map.of(12, 8));
        var view = (InventoryView) Proxy.newProxyInstance(InventoryView.class.getClassLoader(),
                new Class<?>[]{InventoryView.class}, (self, method, args) -> {
                    if (method.getName().equals("convertSlot")) return args[0];
                    throw new AssertionError(method.getName());
                });
        var click = new InventoryClickEvent(view, InventoryType.SlotType.RESULT, 12,
                ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY);
        var slots = new ItemStack[1];
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        var inventory = (PlayerInventory) Proxy.newProxyInstance(PlayerInventory.class.getClassLoader(),
                new Class<?>[]{PlayerInventory.class}, (self, method, args) -> switch (method.getName()) {
                    case "getStorageContents" -> slots;
                    case "addItem" -> {
                        slots[0] = ((ItemStack[]) args[0])[0].clone();
                        if (attempts.incrementAndGet() == 1) throw new IllegalStateException("rejected after insert");
                        yield new java.util.HashMap<Integer, ItemStack>();
                    }
                    case "setStorageContents" -> {
                        slots[0] = ((ItemStack[]) args[0])[0];
                        yield null;
                    }
                    default -> throw new AssertionError(method.getName());
                });
        UUID playerId = UUID.randomUUID();
        var player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (self, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> playerId;
                    case "getLocation" -> null;
                    case "getInventory" -> inventory;
                    default -> throw new AssertionError(method.getName());
                });

        String taken = "farmersdelight:cooking_pot_taken";
        try (var counts = new GameplayCounterFixture(directory)) {
            assertNull(taker.takeAndDeliver(click, player, 12, 2));
            assertNull(slots[0]);
            assertEquals(2, pot.getInventorySlot(8).getAmount());
            assertEquals(4, ledger(pot).get("rice"));
            assertEquals(0, pot.rewardCalls);
            assertEquals(0, counts.count(playerId, taken));
            assertEquals(0, counts.count(null, taken));

            var delivered = taker.takeAndDeliver(click, player, 12, 2);
            assertNotNull(delivered);
            assertEquals(2, delivered.getAmount());
            assertEquals(2, attempts.get());
            assertNull(taker.takeAndDeliver(click, player, 12, 2));
            assertEquals(2, counts.count(playerId, taken));
            assertEquals(2, counts.count(null, taken));
            assertEquals(0, counts.count(null, "farmersdelight:cooking_pot"));
        }
        assertEquals(2, slots[0].getAmount());
        assertNull(pot.getInventorySlot(8));
        assertTrue(ledger(pot).isEmpty());
        assertEquals(2.0, pot.experience);
        assertEquals(1, pot.rewardCalls);
    }

    @Test
    void nonPositiveRequestsNeverRemoveFood() {
        RewardPot pot = new RewardPot();
        pot.setInventorySlotInternal(8, new CookingPotConcurrencyTest.StubStack(3));
        assertNull(pot.takeOutputSlotPortionForDelivery(8, 0));
        assertNull(pot.takeMealPortion(-1));
        assertEquals(3, pot.getInventorySlot(8).getAmount());
    }

    @Test
    void aRefusedPlayerDeliveryCanRestoreTheTakenMealToItsOutputSlot() {
        RewardPot pot = new RewardPot();
        pot.setInventorySlotInternal(8, new CookingPotConcurrencyTest.StubStack(2));

        CookingPotBlockEntity.TakenMeal taken = pot.takeOutputSlotPortionForDelivery(8, 1);
        assertNotNull(taken);
        assertEquals(1, pot.getInventorySlot(8).getAmount());

        assertTrue(pot.restoreOutputAfterFailedDelivery(8, taken.item()));
        assertEquals(2, pot.getInventorySlot(8).getAmount());
    }

    @ParameterizedTest
    @CsvSource({"1,0", "2,0", "2,2", "1,2"})
    void refusedHandServingRestoresPendingMealAndItsContainer(int pending, int ready) {
        RewardPot pot = new RewardPot();
        var container = new CookingPotConcurrencyTest.StubStack(1);
        pot.setMealContainer(container);
        pot.setInventorySlotInternal(6, new CookingPotConcurrencyTest.StubStack(pending));
        if (ready > 0) {
            pot.setInventorySlotInternal(8, new CookingPotConcurrencyTest.StubStack(ready));
        }

        var taken = pot.useHeldContainerOnPendingMeal(container);
        assertNotNull(taken);
        assertEquals(1, taken.item().getAmount());
        assertTrue(pot.restoreHeldContainerMealAfterFailedDelivery(taken));
        assertEquals(pending, pot.getInventorySlot(6).getAmount());
        var output = pot.getInventorySlot(8);
        assertEquals(ready, output == null ? 0 : output.getAmount());
        assertTrue(pot.isContainerValid(container));
        assertEquals(1, pot.getMealContainer().getAmount());
        assertEquals(0, pot.rewardCalls);
    }

    @Test
    void handServingRestoresTheOriginalSlotInAMultiSlotLayout() {
        var layout = CookingPotLayout.custom(2, 2, 1, 1);
        var pot = new CookingPotBlockEntity(null, new BlockPosKey(0, 0, 0), null, layout, null);
        var container = new CookingPotConcurrencyTest.StubStack(1);
        pot.setMealContainer(container);
        pot.setInventorySlotInternal(2, new CookingPotConcurrencyTest.StubStack(1));
        pot.setInventorySlotInternal(3, new CookingPotConcurrencyTest.StubStack(4));

        var taken = pot.useHeldContainerOnPendingMeal(container);
        assertTrue(pot.restoreHeldContainerMealAfterFailedDelivery(taken));
        assertEquals(1, pot.getInventorySlot(2).getAmount());
        assertEquals(4, pot.getInventorySlot(3).getAmount());
    }

    @Test
    void layoutMigrationKeepsItemRolesAcrossIdenticallySizedLayouts() {
        RewardPot pot = new RewardPot();
        pot.setInventorySlotInternal(7, new CookingPotConcurrencyTest.StubStack(3));
        pot.setInventorySlotInternal(8, new CookingPotConcurrencyTest.StubStack(5));
        var custom = CookingPotLayout.custom(6, 1, 1, 1);
        pot.applyLayout(custom, null);
        assertEquals(3, pot.getInventorySlot(8).getAmount());
        assertEquals(5, pot.getInventorySlot(7).getAmount());
        var data = new net.momirealms.craftengine.libraries.nbt.CompoundTag();
        CookingPotBlockEntityController.saveLayout(data, custom);
        assertEquals(custom, CookingPotBlockEntityController.readLayout(data, CookingPotLayout.DEFAULT));

        pot.applyLayout(CookingPotLayout.custom(6, 1, 1, 0), null);
        assertEquals(custom, pot.getLayout());
        pot.applyLayout(CookingPotLayout.DEFAULT, null);
        assertEquals(3, pot.getInventorySlot(7).getAmount());
        assertEquals(5, pot.getInventorySlot(8).getAmount());
    }

    @Test
    void handServingFromPendingMealDoesNotClaimExperience() throws Exception {
        RewardPot pot = new RewardPot();
        ledger(pot).put("rice", 4);
        pot.setMealContainer(new CookingPotConcurrencyTest.StubStack(1));
        pot.setInventorySlotInternal(6, new CookingPotConcurrencyTest.StubStack(2));

        ItemStack serving = pot.useHeldContainerOnPendingMeal(null, new CookingPotConcurrencyTest.StubStack(1));
        assertNotNull(serving);
        assertEquals(1, serving.getAmount());
        assertEquals(1, pot.getInventorySlot(6).getAmount());
        assertEquals(0, pot.rewardCalls);
        assertEquals(4, ledger(pot).get("rice"));

        pot.setInventorySlotInternal(8, new CookingPotConcurrencyTest.StubStack(1));
        assertNotNull(pot.takeOutputSlotPortionForDelivery(null, 8, 1));
        assertEquals(2.0, pot.experience);
        assertTrue(ledger(pot).isEmpty());
    }

    @Test
    void movingPendingMealsToOutputDoesNotClaimExperience() throws Exception {
        RewardPot pot = new RewardPot();
        ledger(pot).put("rice", 4);
        pot.setMealContainer(new CookingPotConcurrencyTest.StubStack(1));
        pot.setInventorySlotInternal(6, new CookingPotConcurrencyTest.StubStack(2));
        pot.setInventorySlotInternal(7, new CookingPotConcurrencyTest.StubStack(1));

        pot.tryMovePendingToOutput();
        assertEquals(1, pot.getInventorySlot(8).getAmount());
        assertEquals(1, pot.getInventorySlot(6).getAmount());
        assertEquals(0, pot.rewardCalls);
        assertEquals(4, ledger(pot).get("rice"));
    }

    @Test
    void accumulatedRecipesSurviveSaveAndLoad() throws Exception {
        RewardPot pot = new RewardPot();
        ledger(pot).putAll(Map.of("rice", 4, "stew", 3));
        var data = pot.saveUsedRecipes();

        RewardPot restored = new RewardPot();
        restored.loadUsedRecipes(data);
        assertEquals(Map.of("rice", 4, "stew", 3), ledger(restored));
        assertEquals(3.5, restored.collectUsedRecipeExperience(id -> 0.5));

        var afterClaim = restored.saveUsedRecipes();
        RewardPot reloaded = new RewardPot();
        reloaded.loadUsedRecipes(afterClaim);
        assertEquals(0.0, reloaded.collectUsedRecipeExperience(id -> 0.5));
    }

    @Test
    void loadingAnOldSaveClearsStaleRecipeExperience() throws Exception {
        RewardPot restored = new RewardPot();
        ledger(restored).put("stale", 8);
        restored.loadUsedRecipes(null);
        assertTrue(ledger(restored).isEmpty());
    }

    @Test
    void concurrentClaimsCannotDuplicateExperience() throws Exception {
        RewardPot pot = new RewardPot();
        ledger(pot).put("rice", 64);
        try (var executor = Executors.newFixedThreadPool(4)) {
            Callable<Double> claim = () -> pot.collectUsedRecipeExperience(id -> 0.25);
            double total = 0;
            for (var result : executor.invokeAll(List.of(claim, claim, claim, claim))) total += result.get();
            assertEquals(16.0, total);
        }
        assertEquals(0.0, pot.collectUsedRecipeExperience(id -> 0.25));
    }

    @Test
    void invalidRecipeExperienceCannotPoisonTheValidReward() throws Exception {
        RewardPot pot = new RewardPot();
        ledger(pot).putAll(Map.of("rice", 3, "invalid", 4, "negative", 5));
        assertEquals(1.5, pot.collectUsedRecipeExperience(id -> switch (id) {
            case "rice" -> 0.5;
            case "negative" -> -2;
            default -> Double.NaN;
        }));
        assertTrue(ledger(pot).isEmpty());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Integer> ledger(CookingPotBlockEntity pot) throws Exception {
        Field field = CookingPotBlockEntity.class.getDeclaredField("usedRecipeTracker");
        field.setAccessible(true);
        return (Map<String, Integer>) field.get(pot);
    }

    private static final class RewardPot extends CookingPotBlockEntity {
        double experience;
        int rewardCalls;
        RewardPot() { super(null, new BlockPosKey(0, 0, 0), null, CookingPotLayout.DEFAULT, null); }
        @Override public void awardUsedRecipes(Player player, ItemStack result) {
            assertNotNull(result);
            rewardCalls++;
            experience += collectUsedRecipeExperience(id -> 0.5);
        }
    }
}
