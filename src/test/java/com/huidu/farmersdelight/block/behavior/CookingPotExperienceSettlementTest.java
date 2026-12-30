package com.huidu.farmersdelight.block.behavior;

import com.huidu.farmersdelight.api.util.ItemDelivery.Outcome;
import com.huidu.farmersdelight.gui.CookingPotOutputTaker;
import com.huidu.farmersdelight.statistics.GameplayCounterFixture;
import com.huidu.farmersdelight.util.BlockPosKey;
import net.momirealms.craftengine.libraries.nbt.CompoundTag;
import net.momirealms.craftengine.libraries.nbt.ListTag;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Item;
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
    void fillingSkipsSameMaterialVariantsThatCannotServeTheMeal() {
        var required = new CookingPotConcurrencyTest.StubStack(1);
        var plain = new CookingPotConcurrencyTest.StubStack(3);
        // A different component set on the same material fails the required stack's isSimilar check.
        ItemStack named = new ItemStack() {
            @Override public Material getType() { return required.getType(); }
            @Override public int getAmount() { return 1; }
        };
        assertFalse(required.isSimilar(named));
        assertFalse(CookingPotBlockEntity.isSameContainer(required, null));
        var selected = List.of(named, plain).stream()
                .filter(item -> CookingPotBlockEntity.isSameContainer(required, item, ignored -> null))
                .findFirst().orElseThrow();
        assertSame(plain, selected);
        assertEquals(1, named.getAmount());

        var pot = new RewardPot();
        pot.setMealContainer(required);
        pot.setInventorySlotInternal(6, new CookingPotConcurrencyTest.StubStack(1));
        pot.setInventorySlot(7, selected);
        assertTrue(pot.isContainerValid(selected));
        pot.tryMovePendingToOutput();
        assertNull(pot.getInventorySlot(6));
        assertEquals(2, pot.getInventorySlot(7).getAmount());
        assertEquals(1, pot.getInventorySlot(8).getAmount());
    }

    @Test
    void differentComponentsRequireTheSameCraftEngineContainerId() {
        var required = new CookingPotConcurrencyTest.StubStack(1);
        ItemStack variant = new ItemStack() {
            @Override public Material getType() { return required.getType(); }
        };
        assertTrue(CookingPotBlockEntity.isSameContainer(required, variant, ignored -> "test:bowl"));
        assertFalse(CookingPotBlockEntity.isSameContainer(required, variant,
                item -> item == required ? "test:bowl" : "test:other_bowl"));
        assertFalse(CookingPotBlockEntity.isSameContainer(required, variant,
                item -> item == required ? "test:bowl" : null));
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

    @ParameterizedTest
    @CsvSource({"false,1", "false,2", "true,1", "true,2"})
    void containerIsReservedBeforeDeliveryAndHotbarChangesNeverOverwriteAnotherItem(boolean offhand, int amount) {
        ItemStack[] slots = new ItemStack[41];
        int source = offhand ? 40 : 0;
        slots[source] = new CookingPotConcurrencyTest.StubStack(amount, Material.BOWL);
        var selected = new java.util.concurrent.atomic.AtomicInteger();
        var replacement = new CookingPotConcurrencyTest.StubStack(7, Material.DIAMOND);
        var inventory = (PlayerInventory) Proxy.newProxyInstance(PlayerInventory.class.getClassLoader(),
                new Class<?>[]{PlayerInventory.class}, (self, method, args) -> switch (method.getName()) {
                    case "getHeldItemSlot" -> selected.get();
                    case "getItem" -> slots[(int) args[0]];
                    case "setItem" -> { slots[(int) args[0]] = (ItemStack) args[1]; yield null; }
                    case "getStorageContents" -> java.util.Arrays.copyOf(slots, 36);
                    case "addItem" -> {
                        assertEquals(amount - 1, slots[source] == null ? 0 : slots[source].getAmount());
                        selected.set(1);
                        slots[source] = replacement;
                        slots[1] = new CookingPotConcurrencyTest.StubStack(5, Material.GOLD_INGOT);
                        slots[2] = ((ItemStack[]) args[0])[0];
                        yield new java.util.HashMap<Integer, ItemStack>();
                    }
                    default -> throw new AssertionError(method.getName());
                });
        var player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (self, method, args) -> switch (method.getName()) {
                    case "getGameMode" -> org.bukkit.GameMode.SURVIVAL;
                    case "getInventory" -> inventory;
                    default -> throw new AssertionError(method.getName());
                });
        assertEquals(Outcome.ACCEPTED, CookingPotBlockBehavior.deliverWithContainer(player, offhand, slots[source], null,
                new CookingPotConcurrencyTest.StubStack(1)));
        assertSame(replacement, slots[source]);
        assertEquals(5, slots[1].getAmount());
        assertEquals(1, slots[2].getAmount());
    }

    @ParameterizedTest
    @CsvSource({"false,1", "false,2", "true,1", "true,2"})
    void failedDeliveryRefundsOnlyTheOriginalContainerSlot(boolean offhand, int amount) {
        ItemStack[] slots = new ItemStack[41];
        int source = offhand ? 40 : 0;
        slots[source] = new CookingPotConcurrencyTest.StubStack(amount, Material.BOWL);
        var selected = new java.util.concurrent.atomic.AtomicInteger();
        var inventory = (PlayerInventory) Proxy.newProxyInstance(PlayerInventory.class.getClassLoader(),
                new Class<?>[]{PlayerInventory.class}, (self, method, args) -> switch (method.getName()) {
                    case "getHeldItemSlot" -> selected.get();
                    case "getItem" -> slots[(int) args[0]];
                    case "setItem" -> { slots[(int) args[0]] = (ItemStack) args[1]; yield null; }
                    case "getStorageContents" -> java.util.Arrays.copyOf(slots, 36);
                    case "addItem" -> {
                        assertEquals(amount - 1, slots[source] == null ? 0 : slots[source].getAmount());
                        selected.set(1);
                        slots[1] = new CookingPotConcurrencyTest.StubStack(5, Material.GOLD_INGOT);
                        throw new IllegalStateException("refused before insertion");
                    }
                    default -> throw new AssertionError(method.getName());
                });
        var player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (self, method, args) -> switch (method.getName()) {
                    case "getGameMode" -> org.bukkit.GameMode.SURVIVAL;
                    case "getInventory" -> inventory;
                    default -> throw new AssertionError(method.getName());
                });
        assertEquals(Outcome.REFUSED, CookingPotBlockBehavior.deliverWithContainer(player, offhand, slots[source], null,
                new CookingPotConcurrencyTest.StubStack(1)));
        assertEquals(amount, slots[source].getAmount());
        assertEquals(Material.BOWL, slots[source].getType());
        assertEquals(5, slots[1].getAmount());
        assertNull(slots[2]);
    }

    @Test
    void changedCursorCapacityRefusesTheWholeTakeWithoutAnyOverflowOrCursorWrite() {
        RewardPot pot = new RewardPot();
        pot.setInventorySlotInternal(8, new CookingPotConcurrencyTest.StubStack(2));
        var taker = new CookingPotOutputTaker(pot, Map.of(12, 8));
        ItemStack cursor = new CookingPotConcurrencyTest.StubStack(62);
        var top = Proxy.newProxyInstance(PlayerInventory.class.getClassLoader(),
                new Class<?>[]{org.bukkit.inventory.Inventory.class}, (self, method, args) -> {
                    if (method.getName().equals("getMaxStackSize")) return 64;
                    throw new AssertionError(method.getName());
                });
        var view = (InventoryView) Proxy.newProxyInstance(InventoryView.class.getClassLoader(),
                new Class<?>[]{InventoryView.class}, (self, method, args) -> switch (method.getName()) {
                    case "convertSlot" -> args[0];
                    case "getCursor" -> cursor;
                    case "getTopInventory" -> top;
                    default -> throw new AssertionError(method.getName());
                });
        var player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (self, method, args) -> { throw new AssertionError(method.getName()); });
        var click = new InventoryClickEvent(view, InventoryType.SlotType.RESULT, 12,
                ClickType.LEFT, InventoryAction.PICKUP_ALL);
        int request = taker.resolveOutputTakeAmount(click, 12);
        assertEquals(2, request);
        cursor.setAmount(63);
        assertNull(taker.takeAndDeliver(click, player, 12, request));
        assertEquals(63, cursor.getAmount());
        assertEquals(2, pot.getInventorySlot(8).getAmount());
        assertEquals(0, pot.rewardCalls);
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
                    case "setItem" -> {
                        assertEquals(0, args[0]);
                        slots[0] = (ItemStack) args[1];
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

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"shift", "main", "offhand", "creative"})
    void alteredWorldDropCommitsOnceWithoutExperienceOrCredit(String path, @TempDir Path directory) throws Exception {
        var pot = new RewardPot();
        ledger(pot).put("rice", 4);
        boolean shift = path.equals("shift");
        int output = shift ? 8 : 6;
        pot.setInventorySlotInternal(output, new CookingPotConcurrencyTest.StubStack(1));
        var bowl = new CookingPotConcurrencyTest.StubStack(2);
        if (!shift) pot.setMealContainer(new CookingPotConcurrencyTest.StubStack(1));
        int source = path.equals("offhand") ? 40 : 0;
        var slots = new ItemStack[41];
        slots[source] = bowl;
        UUID id = UUID.randomUUID();
        var drops = new java.util.concurrent.atomic.AtomicInteger();
        Item changed = proxy(Item.class, (self, method, args) -> switch (method.getName()) {
            case "isValid" -> true;
            case "getItemStack" -> new CookingPotConcurrencyTest.StubStack(2);
            default -> throw new AssertionError(method);
        });
        World world = proxy(World.class, (self, method, args) -> switch (method.getName()) {
            case "dropItemNaturally" -> {
                drops.incrementAndGet();
                assertEquals(1, ((ItemStack) args[1]).getAmount());
                yield changed;
            }
            case "toString" -> "test";
            default -> throw new AssertionError(method);
        });
        Location at = new Location(world, 1, 2, 3);
        PlayerInventory inventory = proxy(PlayerInventory.class, (self, method, args) -> switch (method.getName()) {
            case "getHeldItemSlot" -> 0;
            case "getItem" -> slots[(int) args[0]];
            case "setItem" -> { slots[(int) args[0]] = (ItemStack) args[1]; yield null; }
            case "getStorageContents" -> java.util.Arrays.copyOf(slots, 36);
            case "addItem" -> new java.util.HashMap<>(Map.of(0, ((ItemStack[]) args[0])[0]));
            default -> throw new AssertionError(method);
        });
        Player player = proxy(Player.class, (self, method, args) -> switch (method.getName()) {
            case "getInventory" -> inventory;
            case "getUniqueId" -> id;
            case "getLocation" -> at;
            case "getGameMode" -> path.equals("creative") ? org.bukkit.GameMode.CREATIVE : org.bukkit.GameMode.SURVIVAL;
            default -> throw new AssertionError(method);
        });
        Field server = Bukkit.class.getDeclaredField("server");
        server.setAccessible(true);
        Object previous = server.get(null);
        try (var counts = new GameplayCounterFixture(directory)) {
            server.set(null, proxy(Server.class, (self, method, args) -> {
                if (method.getName().equals("getLogger")) return java.util.logging.Logger.getAnonymousLogger();
                throw new AssertionError(method);
            }));
            if (shift) {
                var taker = new CookingPotOutputTaker(pot, Map.of(12, 8));
                InventoryView view = proxy(InventoryView.class, (self, method, args) -> {
                    if (method.getName().equals("convertSlot")) return args[0];
                    throw new AssertionError(method);
                });
                var click = new InventoryClickEvent(view, InventoryType.SlotType.RESULT, 12,
                        ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY);
                assertNull(taker.takeAndDeliver(click, player, 12, 1));
                assertNull(taker.takeAndDeliver(click, player, 12, 1));
            } else {
                var serving = pot.deliverHeldServingWithReceipt(bowl,
                        meal -> CookingPotBlockBehavior.deliverWithContainer(player, source == 40, bowl, at, meal));
                assertNotNull(serving);
                assertFalse(serving.confirmed());
                assertNull(pot.getMealContainer());
                assertEquals(path.equals("creative") ? 2 : 1, slots[source].getAmount());
            }
            assertEquals(1, drops.get());
            assertNull(pot.getInventorySlot(output));
            assertFalse(pot.hasOutputReservation());
            assertEquals(4, ledger(pot).get("rice"));
            assertEquals(0, pot.rewardCalls);
            assertEquals(0, counts.count(id, "farmersdelight:cooking_pot_taken"));
            assertEquals(0, counts.count(null, "farmersdelight:cooking_pot_taken"));
        } finally {
            server.set(null, previous);
        }
    }

    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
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

    @ParameterizedTest
    @CsvSource({"64,2", "1,2", "16,17", "1,1", "1,64"})
    void pendingCapacityAndReceiptKeepLowLimitMealsIntact(int max, int count) throws Exception {
        RewardPot pot = new RewardPot();
        var bowl = new CookingPotConcurrencyTest.StubStack(2);
        pot.setMealContainer(new CookingPotConcurrencyTest.StubStack(1));
        pot.setInventorySlotInternal(6, new CookingPotConcurrencyTest.StubStack(count, Material.STONE, max));
        pot.setInventorySlotInternal(8, new CookingPotConcurrencyTest.StubStack(1));
        ledger(pot).put("stew", 4);
        var taken = pot.useHeldContainerOnPendingMeal(bowl);
        assertTrue(pot.restoreHeldContainerMealAfterFailedDelivery(taken));
        assertEquals(count, pot.getInventorySlot(6).getAmount());
        long version = pot.getInventoryVersion();
        assertNull(pot.deliverHeldServing(bowl, portion -> {
            assertEquals(1, portion.getAmount());
            portion.setAmount(0);
            assertNull(pot.deliverHeldServing(bowl, nested -> fail("duplicate serving")));
            assertNull(pot.useHeldContainerOnPendingMeal(bowl));
            assertFalse(pot.removeForAutomation(6, pot.getInventorySlot(6), pot.getInventorySlot(6), 1));
            pot.tryMovePendingToOutput();
            assertEquals(count, CookingPotBlockEntityController.snapshot(pot, false).items()[6].getAmount());
            return false;
        }));
        assertThrows(IllegalStateException.class, () -> pot.deliverHeldServing(bowl, portion -> {
            throw new IllegalStateException("refused");
        }));
        assertFalse(pot.hasOutputReservation());
        assertEquals(version, pot.getInventoryVersion());
        assertEquals(2, bowl.getAmount());
        assertEquals(1, pot.getInventorySlot(8).getAmount());
        assertEquals(1, pot.getMealContainer().getAmount());
        assertEquals(count, pot.getInventorySlot(6).getAmount());
        assertEquals(1, pot.deliverHeldServing(bowl, portion -> true).getAmount());
        assertEquals(count == 1, pot.getMealContainer() == null);
        if (count == 1) assertNull(pot.getInventorySlot(6));
        else assertEquals(count - 1, pot.getInventorySlot(6).getAmount());
        assertEquals(4, ledger(pot).get("stew"));
        assertEquals(0, pot.rewardCalls);
    }

    private static CompoundTag mealData() {
        var data = new CompoundTag();
        data.putInt("data_version", 1234);
        var items = new ListTag();
        for (int slot : new int[]{0, 6, 8}) {
            var entry = new CompoundTag();
            entry.putInt("slot", slot);
            entry.putInt("amount", slot == 6 ? 17 : 1);
            items.add(entry);
        }
        data.put("items", items);
        var container = new CompoundTag();
        container.putInt("amount", 1);
        data.put("meal_container", container);
        var recipes = new CompoundTag();
        recipes.putInt("stew", 3);
        data.put("recipes_used", recipes);
        return data;
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {0, 6, 8, -1, -2})
    void undecodableBatchIsPreservedUntilAllItemsAndContainerAreReadable(int badSlot) throws Exception {
        var data = mealData();
        var original = data.copy();
        RewardPot pot = new RewardPot();
        CookingPotBlockEntityController.loadDataIntoEntity(pot, data, (tag, version) -> {
            assertEquals(1234, version);
            CompoundTag entry = (CompoundTag) tag;
            int slot = entry.getInt("slot", -1);
            entry.putInt("amount", 0);
            if (badSlot == -2) throw new IllegalArgumentException("codec");
            return slot == badSlot ? null : new CookingPotConcurrencyTest.StubStack(1);
        });
        assertTrue(pot.isInventoryLocked());
        assertEquals(original, data);
        var input = new CookingPotConcurrencyTest.StubStack(2);
        pot.setInventorySlot(0, input);
        pot.setInventorySlotInternal(6, input);
        pot.tryMovePendingToOutput();
        assertEquals(2, pot.insertIngredientStack(input).getAmount());
        assertEquals(2, pot.insertContainerStack(input).getAmount());
        assertNull(pot.deliverHeldServing(input, item -> fail("no serving while locked")));
        assertNull(pot.deliverOutput(8, 1, item -> fail("no output while locked")));
        assertFalse(pot.hasStoredContents());
        assertTrue(ledger(pot).isEmpty());
        data.remove("items");
        var saved = CookingPotBlockEntityController.saveData(pot);
        assertEquals(original, saved);
        saved.remove("meal_container");
        var retry = CookingPotBlockEntityController.saveData(pot);
        assertEquals(original, retry);
        CookingPotBlockEntityController.loadDataIntoEntity(pot, retry, (tag, version) -> {
            assertEquals(1234, version);
            return new CookingPotConcurrencyTest.StubStack(((CompoundTag) tag).getInt("amount"));
        });
        assertFalse(pot.isInventoryLocked());
        pot.tryMovePendingToOutput();
        assertEquals(1, pot.getInventorySlot(0).getAmount());
        assertEquals(17, pot.getInventorySlot(6).getAmount());
        assertEquals(1, pot.getInventorySlot(8).getAmount());
        assertEquals(1, pot.getMealContainer().getAmount());
        assertEquals(Map.of("stew", 3), ledger(pot));
    }

    @Test
    void forcedRemovalArchivesTheWholeLockedBatchEvenWithEmptyLiveSlots() {
        var pot = new RewardPot();
        assertNull(CookingPotBlockEntityController.saveDataForRemoval(pot));
        var data = mealData();
        var original = data.copy();
        CookingPotBlockEntityController.loadDataIntoEntity(pot, data, (tag, version) ->
                ((CompoundTag) tag).getInt("slot", -1) == 6 ? null : new CookingPotConcurrencyTest.StubStack(1));
        assertTrue(pot.isInventoryLocked());
        assertFalse(pot.hasStoredContents());
        data.remove("items");
        var archive = CookingPotBlockEntityController.saveDataForRemoval(pot);
        assertEquals(original, archive);
        archive.remove("recipes_used");
        assertEquals(original, CookingPotBlockEntityController.saveData(pot));
    }

    @Test
    void oversizeOrAmbiguousSlotsNeverFallBackToCurrentLayout() {
        var data = mealData();
        var current = CookingPotLayout.DEFAULT;
        assertSame(current, CookingPotBlockEntityController.readLayout(data, current));
        CookingPotBlockEntityController.saveLayout(data, current);
        var layout = data.getCompound("slot_layout");
        layout.remove("default");
        assertNull(CookingPotBlockEntityController.readLayout(data, current));
        layout.putString("default", "false");
        assertNull(CookingPotBlockEntityController.readLayout(data, current));
        var maximum = CookingPotLayout.custom(51, 1, 1, 1);
        CookingPotBlockEntityController.saveLayout(data, maximum);
        assertEquals(maximum, CookingPotBlockEntityController.readLayout(data, current));
        assertThrows(IllegalArgumentException.class, () -> CookingPotLayout.custom(52, 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> CookingPotLayout.custom(Integer.MAX_VALUE, 1, 1, 1));
        data.getCompound("slot_layout").putInt("input", 52);
        data.getList("items").getCompound(2).putInt("slot", 54);
        var pot = new RewardPot();
        CookingPotBlockEntityController.loadDataIntoEntity(pot, data, (tag, version) -> fail("unsafe layout"));
        assertTrue(pot.isInventoryLocked());
        assertEquals(data, CookingPotBlockEntityController.saveData(pot));
        data.remove("slot_layout");
        for (int slot : new int[]{-1, 0, 9}) {
            data.getList("items").getCompound(2).putInt("slot", slot);
            CookingPotBlockEntityController.loadDataIntoEntity(pot, data,
                    (tag, version) -> new CookingPotConcurrencyTest.StubStack(1));
            assertTrue(pot.isInventoryLocked());
            assertEquals(data, CookingPotBlockEntityController.saveData(pot));
        }
    }

    @Test
    void boardKeepsCarvingAndVersionAcrossDecoderFailure() {
        var board = new CuttingBoardBlockEntity(null, new BlockPosKey(1, 2, 3), null);
        var data = new CompoundTag();
        data.putInt("data_version", 123);
        data.putBoolean("item_carved", true);
        data.put("stored_item", new CompoundTag());
        var original = data.copy();
        assertNull(CuttingBoardBlockEntityController.decodeItem(board, data, null, (tag, version) -> {
            ((CompoundTag) tag).putInt("mutated", 1);
            throw new IllegalStateException("codec");
        }));
        assertTrue(board.isInventoryLocked());
        assertEquals(original, data);
        assertThrows(IllegalStateException.class, () -> board.setStoredItem(new CookingPotConcurrencyTest.StubStack(1),
                null, board.getPosKey(), null));
        assertNull(CuttingBoardBlockEntityController.decodeItem(board, data, null, (tag, version) -> null));
        assertTrue(board.isInventoryLocked());
        var archive = board.preservedInventory();
        assertEquals(original, archive);
        archive.remove("stored_item");
        assertEquals(original, board.preservedInventory());
        assertEquals(3, CuttingBoardBlockEntityController.decodeItem(board, data, null, (tag, version) -> {
            assertEquals(123, version);
            return new CookingPotConcurrencyTest.StubStack(3);
        }).getAmount());
        assertFalse(board.isInventoryLocked());
        assertNull(board.preservedInventory());
        assertEquals(original, data);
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
