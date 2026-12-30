package com.huidu.farmersdelight.block.behavior;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.event.FarmersDelightCookStartEvent;
import com.huidu.farmersdelight.api.event.FarmersDelightProduceEvent;
import com.huidu.farmersdelight.recipe.CookingPotRecipe;
import com.huidu.farmersdelight.api.rule.RecipeConditions;
import com.huidu.farmersdelight.api.rule.RecipeContext;
import com.huidu.farmersdelight.api.util.ItemDelivery.Outcome;
import com.huidu.farmersdelight.statistics.GameplayCounters;
import com.huidu.farmersdelight.util.BlockPosKey;
import com.huidu.farmersdelight.util.ItemUtils;
import net.momirealms.craftengine.core.world.BlockPos;
import net.momirealms.craftengine.libraries.nbt.CompoundTag;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.ApiStatus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToDoubleFunction;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public class CookingPotBlockEntity {

    // Per-slot stack limit used when calculating comparator fullness.
    private static final int SLOT_STACK_LIMIT = 64;

    private final BlockPosKey posKey;
    private volatile World world;
    private volatile CookingPotLayout layout;
    private volatile String recipeGroupId;
    // volatile: layout changes replace these arrays wholesale under inventoryLock, but region threads
    // read them outside the lock via getInventoryInternal() -- this safely publishes the new references.
    private volatile ItemStack[] inventory;
    // Inventory version: incremented on every write to the inventory array, lets the GUI cheaply detect
    // "did the pot change" and skip a full input-slot rescan when unchanged. volatile so GUI threads see the latest value.
    private volatile long inventoryVersion;
    private volatile CompoundTag unreadableInventory;
    // Cooking, claims and persistence share inventoryLock so a save cannot capture a partial settlement.
    private final Map<String, Integer> usedRecipeTracker = new HashMap<>();
    private final AtomicInteger cookingProgress = new AtomicInteger(0);
    private final AtomicInteger cookingDuration = new AtomicInteger(200);
    private final AtomicBoolean hasHeatSource = new AtomicBoolean(false);
    private final AtomicReference<CookingPotRecipe> currentRecipe = new AtomicReference<>(null);
    // The recipe the accumulated cookingProgress belongs to. Only the pot tick replaces it (see
    // beginCookingRecipe), so it survives the passes where no recipe matches at all — an ingredient swap
    // normally goes through such a pass, and comparing against canCook's per-pass result would let the bar
    // carry over into a different dish.
    private final AtomicReference<String> progressRecipeId = new AtomicReference<>(null);
    // Recipe recorded by canCookInternal on the no-match to match transition, parked here until the
    // caller has released inventoryLock/cookingLock and can dispatch FarmersDelightCookStartEvent
    // without holding this block entity's monitors. Only the transition is recorded, so a pot that
    // keeps cooking the same batch parks nothing and the event stays an edge, not a per-tick signal.
    private final AtomicReference<CookingPotRecipe> pendingCookStart = new AtomicReference<>(null);
    private final AtomicReference<ItemStack> mealContainerStack = new AtomicReference<>(null);
    private final Object inventoryLock = new Object();
    // The source stays in the pot until the player's inventory or world accepts it.
    private int reservedOutputSlot = -1;
    private final Object cookingLock = new Object();
    private final FarmersDelightPlugin plugin;
    private final CookingPotCraftingHandler craftingHandler;

    public CookingPotBlockEntity(BlockPosKey posKey) {
        this(null, posKey, null, CookingPotLayout.DEFAULT, null);
    }

    public CookingPotBlockEntity(BlockPosKey posKey, World world) {
        this(null, posKey, world, CookingPotLayout.DEFAULT, null);
    }

    public CookingPotBlockEntity(BlockPosKey posKey, World world, CookingPotLayout layout, String recipeGroupId) {
        this(null, posKey, world, layout, recipeGroupId);
    }

    /**
     * @param plugin the running plugin, or null in a unit test that does not exercise the plugin paths
     */
    public CookingPotBlockEntity(FarmersDelightPlugin plugin, BlockPosKey posKey, World world,
                                 CookingPotLayout layout, String recipeGroupId) {
        this.plugin = plugin;
        this.posKey = posKey;
        this.world = world;
        this.layout = layout != null ? layout : CookingPotLayout.DEFAULT;
        this.recipeGroupId = normalizeBlank(recipeGroupId);
        this.inventory = new ItemStack[this.layout.size()];
        this.craftingHandler = new CookingPotCraftingHandler(this);
    }

    public void setWorld(World world) {
        this.world = world;
    }

    /** The plugin this entity was created with, or null in a unit test that did not supply one. */
    public FarmersDelightPlugin plugin() {
        return plugin;
    }

    public World getWorld() {
        return world;
    }

    public BlockPosKey getPosKey() {
        return posKey;
    }

    public BlockPos getPos() {
        return posKey.toBlockPos();
    }

    public ItemStack[] getInventory() {
        synchronized (inventoryLock) {
            ItemStack[] snapshot = new ItemStack[inventory.length];
            for (int i = 0; i < inventory.length; i++) {
                ItemStack stack = inventory[i];
                snapshot[i] = stack == null ? null : stack.clone();
            }
            return snapshot;
        }
    }
    
    ItemStack[] getInventoryInternal() {
        return inventory;
    }
    
    Object getLock() {
        return inventoryLock;
    }

    public void withInventoryLock(Runnable action) {
        synchronized (inventoryLock) {
            action.run();
        }
    }

    public void applyBehavior(CookingPotBlockBehavior behavior) {
        if (behavior == null) {
            return;
        }
        applyLayout(behavior.getLayout(), behavior.getCustomRecipeGroupId());
    }

    void applyLayout(CookingPotLayout newLayout, String newRecipeGroupId) {
        if (newLayout == null) {
            newLayout = CookingPotLayout.DEFAULT;
        }
        synchronized (inventoryLock) {
            if (reservedOutputSlot >= 0 || isInventoryLocked()) return;
            String normalizedGroup = normalizeBlank(newRecipeGroupId);
            boolean groupChanged = !Objects.equals(this.recipeGroupId, normalizedGroup);
            if (this.layout.equals(newLayout)) {
                this.recipeGroupId = normalizedGroup;
                if (groupChanged) {
                    resetRecipeGroup();
                    bumpInventoryVersion();
                }
                return;
            }
            ItemStack[] migrated = this.layout.migrate(this.inventory, newLayout);
            if (migrated == null) {
                return;
            }
            this.recipeGroupId = normalizedGroup;
            if (groupChanged) resetRecipeGroup();
            this.layout = newLayout;
            this.inventory = migrated;
            bumpInventoryVersion();
        }
    }

    private void resetRecipeGroup() {
        cookingProgress.set(0);
        progressRecipeId.set(null);
        currentRecipe.set(null);
        pendingCookStart.set(null);
    }

    public CookingPotLayout getLayout() {
        return layout;
    }

    public boolean isInventoryLocked() {
        return unreadableInventory != null;
    }

    void preserveInventory(CompoundTag data) {
        synchronized (inventoryLock) {
            unreadableInventory = data.copy();
            bumpInventoryVersion();
        }
    }

    CompoundTag preservedInventory() {
        CompoundTag data = unreadableInventory;
        return data == null ? null : data.copy();
    }

    void restoreInventory(CookingPotLayout savedLayout, ItemStack[] items, CompoundTag recipes,
                          Progress progress, ItemStack container) {
        synchronized (inventoryLock) {
            if (reservedOutputSlot >= 0) throw new IllegalStateException("Cooking pot delivery in progress");
            loadInventory(savedLayout, items);
            loadUsedRecipes(recipes);
            restoreProgress(progress);
            mealContainerStack.set(container);
            unreadableInventory = null;
        }
        syncWorldlyContainer();
    }

    void loadInventory(CookingPotLayout savedLayout, ItemStack[] items) {
        synchronized (inventoryLock) {
            ItemStack[] migrated = savedLayout.equals(this.layout) ? items : savedLayout.migrate(items, this.layout);
            if (migrated == null) {
                this.layout = savedLayout;
                this.inventory = items;
            } else {
                this.inventory = migrated;
            }
            bumpInventoryVersion();
        }
    }

    public String getRecipeGroupId() {
        return recipeGroupId;
    }

    public int getInventorySize() {
        return inventory.length;
    }

    // Package-private so CookingPotCraftingHandler reuses the same validity guard on layout slots.
    boolean isInvalidSlot(int slot) {
        return slot < 0 || slot >= inventory.length;
    }

    public ItemStack getInventorySlot(int slot) {
        synchronized (inventoryLock) {
            if (isInvalidSlot(slot)) {
                return null;
            }
            return copyOrNull(inventory[slot]);
        }
    }

    // Must be called while holding inventoryLock: all writes to the inventory array funnel through here,
    // also bumping the version for the GUI to cheaply detect "did the pot change". version++ runs under the lock, so the non-atomic increment is safe.
    void setSlot(int slot, ItemStack item) {
        inventory[slot] = item;
        inventoryVersion++;
    }

    // Same purpose as setSlot's version bump, for the paths that shrink a stack in place instead of replacing it.
    // An in-place setAmount leaves the array reference untouched, so without this an open GUI keeps showing the
    // pre-consumption count until something else makes it rescan. Callers must hold inventoryLock.
    void bumpInventoryVersion() {
        inventoryVersion++;
    }

    // Inventory version for the GUI to read; the GUI can skip an input-slot rescan when the version is unchanged.
    public long getInventoryVersion() {
        return inventoryVersion;
    }

    public void setInventorySlot(int slot, ItemStack item) {
        synchronized (inventoryLock) {
            if (isInventoryLocked() || isInvalidSlot(slot) || !isExternallyWritableSlot(slot)) {
                return;
            }
            setSlot(slot, copyOrNull(item));
        }
        syncWorldlyContainer();
    }

    /** Internal persistence/controller path that may restore every serialized slot role. */
    void setInventorySlotInternal(int slot, ItemStack item) {
        synchronized (inventoryLock) {
            if (isInventoryLocked() || isInvalidSlot(slot) || reservedOutputSlot == slot) {
                return;
            }
            setSlot(slot, copyOrNull(item));
        }
        syncWorldlyContainer();
    }

    private boolean isExternallyWritableSlot(int slot) {
        CookingPotLayout currentLayout = layout;
        return currentLayout.isInputSlot(slot) || currentLayout.isContainerSlot(slot);
    }

    public List<ItemStack> getIngredientSlots() {
        synchronized (inventoryLock) {
            return getIngredientSlotsInternal();
        }
    }

    public int getComparatorOutput() {
        int occupied = 0;
        float fill = 0.0f;
        synchronized (inventoryLock) {
            if (inventory.length == 0) {
                return 0;
            }
            for (ItemStack item : inventory) {
                // Amount-based empty check — see extractMealPortion for rationale.
                if (item == null || item.getType().isAir() || item.getAmount() <= 0) {
                    continue;
                }
                int slotLimit = Math.max(1, Math.min(SLOT_STACK_LIMIT, item.getMaxStackSize()));
                // A slot can hold more than its nominal limit, so the ratio is capped: an over-full slot is still
                // just full, and without the cap the average can exceed 1 and push the signal past redstone 15.
                fill += Math.min(1.0f, (float) item.getAmount() / (float) slotLimit);
                occupied++;
            }
            fill /= (float) inventory.length;
        }
        return (int) Math.floor(fill * 14.0f) + (occupied > 0 ? 1 : 0);
    }

    private ItemStack copyOrNull(ItemStack item) {
        if (item == null) {
            return null;
        }
        return item.clone();
    }

    private ItemStack getFirstItem(int[] slots) {
        int slot = firstNonEmptySlot(slots);
        return slot < 0 ? null : copyOrNull(inventory[slot]);
    }

    private int firstNonEmptySlot(int[] slots) {
        if (slots == null) {
            return -1;
        }
        for (int slot : slots) {
            if (isInvalidSlot(slot)) {
                continue;
            }
            ItemStack item = inventory[slot];
            // Amount-based empty check — see extractMealPortion for rationale.
            if (item != null && item.getAmount() > 0) {
                return slot;
            }
        }
        return -1;
    }

    private boolean hasAnyItem(int[] slots) {
        return firstNonEmptySlot(slots) >= 0;
    }

    // Package-private so CookingPotCraftingHandler marks the chunk dirty after consuming ingredients.
    void syncWorldlyContainer() {
        World currentWorld = world;
        if (currentWorld != null) {
            CookingPotBlockBehavior.markBlockEntityDirty(currentWorld, posKey);
        }
    }

    public ItemStack getContainerItem() {
        synchronized (inventoryLock) {
            return getContainerItemInternal();
        }
    }

    public ItemStack insertIngredientStack(ItemStack item) {
        synchronized (inventoryLock) {
            if (isInventoryLocked()) return copyOrNull(item);
            ItemStack remainder = insertIntoSlots(item, layout.inputSlotsInternal());
            syncWorldlyContainer();
            return remainder;
        }
    }

    public ItemStack insertContainerStack(ItemStack item) {
        synchronized (inventoryLock) {
            if (isInventoryLocked()) return copyOrNull(item);
            ItemStack remainder = insertIntoSlots(item, layout.containerSlotsInternal());
            syncWorldlyContainer();
            return remainder;
        }
    }

    public ItemStack getMealDisplayItem() {
        synchronized (inventoryLock) {
            return getFirstItem(layout.outputSlotsInternal());
        }
    }

    public ItemStack getPackedMealDisplayItem() {
        synchronized (inventoryLock) {
            ItemStack pending = getFirstItem(layout.pendingOutputSlotsInternal());
            return pending != null ? pending : getFirstItem(layout.outputSlotsInternal());
        }
    }

    public boolean hasMealDisplayItem() {
        synchronized (inventoryLock) {
            return hasAnyItem(layout.outputSlotsInternal());
        }
    }

    public ItemStack getPendingOutputItem() {
        synchronized (inventoryLock) {
            return getFirstItem(layout.pendingOutputSlotsInternal());
        }
    }

    public boolean hasPendingOutput() {
        synchronized (inventoryLock) {
            return hasAnyItem(layout.pendingOutputSlotsInternal());
        }
    }

    public boolean hasInput() {
        synchronized (inventoryLock) {
            for (int i : layout.inputSlotsInternal()) {
                ItemStack item = inventory[i];
                if (item != null && !item.getType().isAir()) {
                    return true;
                }
            }
        }
        return false;
    }

    public boolean hasStoredContents() {
        synchronized (inventoryLock) {
            for (ItemStack item : inventory) {
                if (item != null && !item.getType().isAir()) {
                    return true;
                }
            }
        }
        return doesMealHaveContainer();
    }

    public void consumeIngredients(CookingPotRecipe recipe, World world, Location blockLoc) {
        if (isInventoryLocked()) return;
        craftingHandler.consumeIngredients(recipe, world, blockLoc);
    }

    private ItemStack insertIntoSlots(ItemStack item, int[] slots) {
        if (item == null || item.getType().isAir()) {
            return null;
        }
        if (slots == null || slots.length == 0) {
            return item.clone();
        }

        ItemStack pending = item.clone();
        for (int i : slots) {
            if (isInvalidSlot(i)) continue;
            ItemStack existing = inventory[i];
            if (existing == null || existing.getType().isAir() || !isSimilarIgnoringStoredExperience(existing, pending)) {
                continue;
            }

            int space = existing.getMaxStackSize() - existing.getAmount();
            if (space <= 0) {
                continue;
            }

            int moved = Math.min(space, pending.getAmount());
            existing.setAmount(existing.getAmount() + moved);
            bumpInventoryVersion();
            pending.setAmount(pending.getAmount() - moved);
            if (pending.getAmount() <= 0) {
                return null;
            }
        }

        for (int i : slots) {
            if (isInvalidSlot(i)) continue;
            ItemStack existing = inventory[i];
            if (existing != null && !existing.getType().isAir()) {
                continue;
            }

            setSlot(i, pending.clone());
            return null;
        }

        return pending;
    }

    public boolean canCook() {
        boolean result;
        synchronized (inventoryLock) {
            result = canCookInternal();
        }
        // Outside the monitor: a listener may read or even mutate this pot without deadlocking.
        firePendingCookStart();
        return result;
    }

    private void firePendingCookStart() {
        CookingPotRecipe started = pendingCookStart.getAndSet(null);
        if (started == null || !FarmersDelightPlugin.isEnabled0()) {
            return;
        }
        World currentWorld = this.world;
        Location location = currentWorld == null
                ? null
                : new Location(currentWorld, posKey.x(), posKey.y(), posKey.z());
        Bukkit.getPluginManager().callEvent(new FarmersDelightCookStartEvent(
                location, started.getId(), started.getResult(), started.getCookTime()));
    }

    public boolean finishCooking(World world, Location blockLoc) {
        Settlement settlement;
        synchronized (inventoryLock) {
            synchronized (cookingLock) {
                settlement = finishCookingLocked();
            }
        }
        // World state and plugin events stay outside both monitors.
        if (settlement != null) {
            GameplayCounters.recordItem(null, "farmersdelight:cooking_pot", settlement.result());
        }
        syncWorldlyContainer();
        // Same reason as canCook: dispatch after both monitors are released.
        firePendingCookStart();
        if (settlement != null) {
            craftingHandler.ejectRemainders(world, blockLoc, settlement.remainders());
            fireCookFinished(world, blockLoc, settlement.result());
        }
        return settlement != null;
    }

    private Settlement finishCookingLocked() {
        if (isInventoryLocked() || reservedOutputSlot >= 0) return null;
        CookingPotRecipe previous = currentRecipe.get();
        if (!canCookInternal()) return null;
        CookingPotRecipe recipe = currentRecipe.get();
        if (recipe == null || (previous != null && previous != recipe)
                || plugin.getCookingPotRecipes().recipeGeneration() != canCookRecipeGeneration) return null;

        ItemStack resultItem = recipe.getResult();
        if (resultItem == null) return null;

        ItemStack outputItem = resultItem.clone();
        CookingPotCraftingHandler.Consumption consumption = craftingHandler.prepareConsumption(recipe);
        if (consumption == null) return null;

        boolean stored = storeCookedResult(outputItem, recipe);
        if (!stored) {
            cookingProgress.set(getCookingDuration());
            return null;
        }

        List<ItemStack> remainders = craftingHandler.consumeIngredientsInternal(consumption);
        cookingProgress.set(0);
        currentRecipe.set(null);
        return new Settlement(resultItem, remainders);
    }

    private record Settlement(ItemStack result, List<ItemStack> remainders) {
        Settlement {
            remainders = copyStacks(remainders);
        }

        @Override
        public List<ItemStack> remainders() {
            return copyStacks(remainders);
        }

        private static List<ItemStack> copyStacks(List<ItemStack> stacks) {
            List<ItemStack> copy = new ArrayList<>(stacks.size());
            for (ItemStack stack : stacks) {
                copy.add(stack == null ? null : stack.clone());
            }
            return List.copyOf(copy);
        }
    }

    private void fireCookFinished(World world, Location blockLoc, ItemStack result) {
        if (!FarmersDelightPlugin.isEnabled0() || world == null || blockLoc == null || result == null) {
            return;
        }
        // The pot has no authoritative cook. A later player claim is a separate action.
        Bukkit.getPluginManager().callEvent(new FarmersDelightProduceEvent(
                null, "cooking", result, blockLoc));
    }

    // Static results depend on the inventory and the published recipe generation.
    // These fields are guarded by inventoryLock.
    private long canCookVersion = -1L;
    private long canCookRecipeGeneration = -1L;
    private boolean canCookResult;

    private boolean canCookInternal() {
        if (isInventoryLocked() || plugin == null || !FarmersDelightPlugin.isEnabled0()) return false;
        var recipes = plugin.getCookingPotRecipes();
        if (recipes == null) return false;
        return canCookInternal(recipes.recipeGeneration(),
                () -> recipes.matchRecipe(getIngredientSlotsInternal(), getContainerItemInternal(), recipeGroupId),
                this::hasRoomForResult);
    }

    boolean canCookInternal(long generation, Supplier<CookingPotRecipe> matchRecipe,
                            Predicate<CookingPotRecipe> roomForResult) {
        boolean dynamic = RecipeConditions.hasConditions();
        if (!dynamic && inventoryVersion == canCookVersion && generation == canCookRecipeGeneration) {
            return canCookResult;
        }
        if (generation != canCookRecipeGeneration) {
            currentRecipe.set(null);
            pendingCookStart.set(null);
        }
        canCookResult = computeCanCook(matchRecipe, roomForResult);
        canCookVersion = dynamic ? -1L : inventoryVersion;
        canCookRecipeGeneration = generation;
        return canCookResult;
    }

    private boolean computeCanCook(Supplier<CookingPotRecipe> matchRecipe,
                                   Predicate<CookingPotRecipe> roomForResult) {
        try {
            CookingPotRecipe previousRecipe = currentRecipe.get();
            CookingPotRecipe recipe = matchRecipe.get();
            if (recipe == null || !conditionsAllow(recipe)) {
                currentRecipe.set(null);
                return false;
            }
            if (!roomForResult.test(recipe)) {
                currentRecipe.set(null);
                return false;
            }

            currentRecipe.set(recipe);
            if (previousRecipe == null) {
                pendingCookStart.set(recipe);
            }
            return true;
        } catch (IllegalStateException e) {
            currentRecipe.set(null);
            return false;
        }
    }

    /** Cheap gate: no registered condition means no context allocation on the cooking hot path. */
    private boolean conditionsAllow(CookingPotRecipe recipe) {
        if (!RecipeConditions.hasConditions()) {
            return true;
        }
        World conditionWorld = this.world;
        Location conditionLocation = conditionWorld == null ? null
                : new Location(conditionWorld, posKey.x(), posKey.y(), posKey.z());
        return RecipeConditions.allMatch(RecipeContext.of(null, conditionLocation, getIngredientSlotsInternal(),
                getContainerItemInternal(), null, "cooking_pot", recipe.getId()));
    }

    private boolean hasRoomForResult(CookingPotRecipe recipe) {
        ItemStack result = recipe.getResult();
        if (result == null || result.getType().isAir() || result.getAmount() <= 0) {
            return false;
        }
        ItemStack requiredContainer = recipe.needsContainer() ? recipe.getContainer() : null;
        if (recipe.needsContainer() && (requiredContainer == null || requiredContainer.getType().isAir())) {
            return false;
        }
        // One container snapshot belongs to the entire pending batch, including custom multi-slot pots.
        // New meals must fit that batch before they can be served into the output slots.
        if (hasAnyItem(layout.pendingOutputSlotsInternal())) {
            ItemStack pendingContainer = mealContainerStack.get();
            boolean pendingNeedsContainer = pendingContainer != null && !pendingContainer.getType().isAir();
            if (recipe.needsContainer() != pendingNeedsContainer
                    || (pendingNeedsContainer && !isSameContainer(requiredContainer, pendingContainer))) {
                return false;
            }
            for (int slot : layout.pendingOutputSlotsInternal()) {
                ItemStack pending = inventory[slot];
                if (pending != null && !pending.getType().isAir() && pending.getAmount() > 0
                        && !pending.isSimilar(result)) {
                    return false;
                }
            }
        }
        return hasSpaceFor(layout.pendingOutputSlotsInternal(), result);
    }

    private List<ItemStack> getIngredientSlotsInternal() {
        List<ItemStack> slots = new ArrayList<>(layout.inputSlotsInternal().length);
        for (int i : layout.inputSlotsInternal()) {
            slots.add(copyOrNull(inventory[i]));
        }
        return slots;
    }

    private ItemStack getContainerItemInternal() {
        return getFirstItem(layout.containerSlotsInternal());
    }

    public boolean doesMealHaveContainer() {
        ItemStack container = mealContainerStack.get();
        return container != null && !container.getType().isAir();
    }
    
    public ItemStack getMealContainer() {
        ItemStack container = mealContainerStack.get();
        return copyOrNull(container);
    }

    public void setMealContainer(ItemStack container) {
        synchronized (inventoryLock) {
            if (isInventoryLocked() || reservedOutputSlot >= 0) return;
            mealContainerStack.set(copyOrNull(container));
            bumpInventoryVersion();
        }
        syncWorldlyContainer();
    }
    
    public boolean isContainerValid(ItemStack containerItem) {
        if (containerItem == null || containerItem.getType().isAir()) return false;
        return isSameContainer(mealContainerStack.get(), containerItem);
    }
    

    public ItemStack useHeldContainerOnPendingMeal(Player player, ItemStack container) {
        // Hand serving bypasses the result slot and leaves recipe XP unclaimed.
        HeldServing meal = useHeldContainerOnPendingMeal(container);
        return meal == null ? null : meal.item();
    }

    HeldServing useHeldContainerOnPendingMeal(ItemStack container) {
        synchronized (inventoryLock) {
            if (isInventoryLocked() || reservedOutputSlot >= 0 || !doesMealHaveContainer() || !isContainerValid(container)) {
                return null;
            }

            int pendingSlot = firstNonEmptySlot(layout.pendingOutputSlotsInternal());
            if (pendingSlot < 0) {
                return null;
            }
            ItemStack meal = inventory[pendingSlot];
            if (meal == null || meal.getType().isAir()) {
                return null;
            }

            ItemStack requiredContainer = mealContainerStack.get().clone();
            ItemStack result = splitItemFromSlot(pendingSlot, 1);
            if (meal.getAmount() <= 0) {
                setSlot(pendingSlot, null);
                if (!hasAnyItem(layout.pendingOutputSlotsInternal())) {
                    mealContainerStack.set(null);
                }
            }

            syncWorldlyContainer();
            return new HeldServing(pendingSlot, result, requiredContainer);
        }
    }

    public ItemStack takeMealPortionForDelivery(Player player, int requestedAmount) {
        TakenMeal meal = takeMealPortionForDelivery(requestedAmount);
        if (meal != null) awardUsedRecipes(player, meal.item());
        return meal == null ? null : meal.item();
    }

    public TakenMeal takeMealPortionForDelivery(int requestedAmount) {
        return TakenMeal.from(extractMealPortion(requestedAmount));
    }

    /** The controller may expose an item only when its last observed stack is still authoritative. */
    boolean removeForAutomation(int slot, ItemStack baseline, ItemStack exposed, int amount) {
        synchronized (inventoryLock) {
            if (isInventoryLocked() || amount <= 0 || isInvalidSlot(slot) || reservedOutputSlot == slot || baseline == null) return false;
            // CE exposes a mutable contents list. Its current entry can differ from the last refresh.
            if (exposed == null || exposed.getAmount() != baseline.getAmount() || !exposed.isSimilar(baseline)) {
                return false;
            }
            ItemStack current = inventory[slot];
            if (current == null || current.getAmount() != baseline.getAmount()
                    || amount > current.getAmount() || !current.isSimilar(baseline)) return false;
            removePortion(slot, amount);
            return true;
        }
    }

    public ItemStack deliverOutput(int slot, int requestedAmount, Predicate<ItemStack> delivery) {
        return deliverOutputWithReceipt(slot, requestedAmount,
                item -> delivery.test(item) ? Outcome.ACCEPTED : Outcome.REFUSED);
    }

    ItemStack deliverHeldServing(ItemStack container, Predicate<ItemStack> delivery) {
        Serving serving = deliverHeldServingWithReceipt(container,
                item -> delivery.test(item) ? Outcome.ACCEPTED : Outcome.REFUSED);
        return serving == null ? null : serving.portion();
    }

    /** Returns only confirmed servings. An archived, unconfirmed delivery still consumes its reservation. */
    public ItemStack deliverOutputWithReceipt(int slot, int amount, Function<ItemStack, Outcome> delivery) {
        Serving serving = deliverPortion(slot, amount, null, delivery);
        return serving != null && serving.confirmed() ? serving.portion() : null;
    }

    record Serving(ItemStack portion, boolean confirmed) {}

    Serving deliverHeldServingWithReceipt(ItemStack container, Function<ItemStack, Outcome> delivery) {
        if (container == null || container.isEmpty()) return null;
        return deliverPortion(-1, 1, container, delivery);
    }

    private Serving deliverPortion(int slot, int requestedAmount, ItemStack container, Function<ItemStack, Outcome> delivery) {
        ItemStack portion;
        synchronized (inventoryLock) {
            if (isInventoryLocked() || reservedOutputSlot >= 0 || requestedAmount <= 0) return null;
            if (container != null) {
                if (!doesMealHaveContainer() || !isContainerValid(container)) return null;
                slot = firstNonEmptySlot(layout.pendingOutputSlotsInternal());
            } else if (!layout.isOutputSlot(slot)) {
                return null;
            }
            if (isInvalidSlot(slot) || inventory[slot] == null || inventory[slot].isEmpty()) {
                return null;
            }
            portion = inventory[slot].clone();
            portion.setAmount(Math.min(requestedAmount, portion.getAmount()));
            reservedOutputSlot = slot;
        }

        // ItemSpawnEvent can re-enter the pot. Never hold its monitor across external delivery.
        Outcome receipt = Outcome.REFUSED;
        try {
            receipt = Objects.requireNonNull(delivery.apply(portion.clone()));
        } finally {
            synchronized (inventoryLock) {
                reservedOutputSlot = -1;
                if (receipt != Outcome.REFUSED) {
                    removePortion(slot, portion.getAmount());
                    if (container != null && !hasAnyItem(layout.pendingOutputSlotsInternal())) {
                        mealContainerStack.set(null);
                    }
                }
            }
        }
        if (receipt == Outcome.REFUSED) return null;
        syncWorldlyContainer();
        if (container == null) tryMovePendingToOutput();
        return new Serving(portion, receipt == Outcome.ACCEPTED);
    }

    public boolean hasOutputReservation() {
        synchronized (inventoryLock) {
            return reservedOutputSlot >= 0;
        }
    }

    boolean isOutputReserved(int slot) {
        synchronized (inventoryLock) {
            return reservedOutputSlot >= 0 && reservedOutputSlot == slot;
        }
    }

    public ItemStack takeOutputSlotPortionForDelivery(Player player, int outputSlot, int requestedAmount) {
        if (!layout.isOutputSlot(outputSlot)) {
            return null;
        }
        TakenMeal meal = TakenMeal.from(extractMealPortion(outputSlot, requestedAmount, true));
        if (meal != null) awardUsedRecipes(player, meal.item());
        return meal == null ? null : meal.item();
    }

    public TakenMeal takeOutputSlotPortionForDelivery(int outputSlot, int requestedAmount) {
        if (!layout.isOutputSlot(outputSlot)) {
            return null;
        }
        // A caller with a rollback path needs the vacated capacity until delivery is confirmed.
        return TakenMeal.from(extractMealPortion(outputSlot, requestedAmount, false));
    }

    /** Restores a portion whose player delivery was refused, keeping the pot as its authoritative owner. */
    public boolean restoreOutputAfterFailedDelivery(int preferredSlot, ItemStack meal) {
        if (meal == null || meal.isEmpty()) {
            return true;
        }
        synchronized (inventoryLock) {
            if (isInventoryLocked() || reservedOutputSlot >= 0 || isInvalidSlot(preferredSlot) || !layout.isOutputSlot(preferredSlot)) {
                return false;
            }
            ItemStack current = inventory[preferredSlot];
            if (current == null || current.isEmpty()) {
                setSlot(preferredSlot, meal.clone());
                syncWorldlyContainer();
                return true;
            }
            if (current.isSimilar(meal) && current.getAmount() + meal.getAmount() <= current.getMaxStackSize()) {
                current.setAmount(current.getAmount() + meal.getAmount());
                bumpInventoryVersion();
                syncWorldlyContainer();
                return true;
            }
            for (int slot : layout.outputSlotsInternal()) {
                if (isInvalidSlot(slot) || slot == preferredSlot) {
                    continue;
                }
                ItemStack other = inventory[slot];
                if (other == null || other.isEmpty()) {
                    setSlot(slot, meal.clone());
                    syncWorldlyContainer();
                    return true;
                }
                if (other.isSimilar(meal) && other.getAmount() + meal.getAmount() <= other.getMaxStackSize()) {
                    other.setAmount(other.getAmount() + meal.getAmount());
                    bumpInventoryVersion();
                    syncWorldlyContainer();
                    return true;
                }
            }
            return false;
        }
    }

    boolean restoreHeldContainerMealAfterFailedDelivery(HeldServing serving) {
        synchronized (inventoryLock) {
            int slot = serving.slot();
            if (isInventoryLocked() || reservedOutputSlot >= 0 || isInvalidSlot(slot) || !layout.isPendingOutputSlot(slot)) {
                return false;
            }
            ItemStack container = mealContainerStack.get();
            if (container != null && !isSameContainer(serving.container(), container)) {
                return false;
            }
            ItemStack meal = serving.item();
            ItemStack current = inventory[slot];
            if (current == null || current.isEmpty()) {
                setSlot(slot, meal.clone());
            } else if (current.isSimilar(meal) && (long) current.getAmount() + meal.getAmount() <= slotStackLimit(slot, current)) {
                current.setAmount(current.getAmount() + meal.getAmount());
                bumpInventoryVersion();
            } else {
                return false;
            }
            mealContainerStack.set(serving.container().clone());
            syncWorldlyContainer();
            return true;
        }
    }

    record HeldServing(int slot, ItemStack item, ItemStack container) {
    }

    public ItemStack takeMealPortion(int requestedAmount) {
        return extractMealPortion(requestedAmount);
    }

    private ItemStack extractMealPortion(int requestedAmount) {
        synchronized (inventoryLock) {
            return extractMealPortion(firstNonEmptySlot(layout.outputSlotsInternal()), requestedAmount, true);
        }
    }

    private ItemStack extractMealPortion(int outputSlot, int requestedAmount, boolean refill) {
        synchronized (inventoryLock) {
            if (requestedAmount <= 0 || isInvalidSlot(outputSlot) || !layout.isOutputSlot(outputSlot)
                    || isInventoryLocked() || reservedOutputSlot == outputSlot) return null;
            ItemStack meal = inventory[outputSlot];
            if (meal == null || meal.getAmount() <= 0) return null;

            int amount = Math.min(requestedAmount, meal.getAmount());
            ItemStack result = meal.clone();
            result.setAmount(amount);
            removePortion(outputSlot, amount);
            if (refill) tryMovePendingToOutput();
            syncWorldlyContainer();
            return result;
        }
    }

    private void removePortion(int slot, int amount) {
        ItemStack meal = inventory[slot];
        if (meal.getAmount() == amount) {
            setSlot(slot, null);
        } else {
            meal.setAmount(meal.getAmount() - amount);
            bumpInventoryVersion();
        }
    }

    public ItemStack takeMealWithExperience(Player player) {
        ItemStack meal;
        synchronized (inventoryLock) {
            int outputSlot = firstNonEmptySlot(layout.outputSlotsInternal());
            if (isInventoryLocked() || outputSlot < 0 || outputSlot == reservedOutputSlot) {
                return null;
            }
            ItemStack item = inventory[outputSlot];
            if (item == null || item.getType().isAir()) {
                return null;
            }
            meal = item;
            setSlot(outputSlot, null);
            tryMovePendingToOutput();
        }
        syncWorldlyContainer();
        awardUsedRecipes(player, meal);
        return meal;
    }

    public void awardUsedRecipes(Player player, ItemStack result) {
        if (player == null || plugin == null || result == null || result.getType().isAir()) return;
        double experience = collectUsedRecipeExperience();
        World currentWorld = world;
        Location location = currentWorld == null ? null
                : new Location(currentWorld, posKey.x() + 0.5, posKey.y() + 1.0, posKey.z() + 0.5);
        plugin.awardCraftingExperience(player, location, result, experience, "cooking_pot");
    }

    public void dropUsedRecipeExperience(Location location) {
        if (plugin == null) return;
        plugin.dropCraftingExperience(location, collectUsedRecipeExperience());
    }

    private double collectUsedRecipeExperience() {
        var recipes = plugin.getCookingPotRecipes();
        if (recipes == null) return 0.0D;
        return collectUsedRecipeExperience(id -> {
            CookingPotRecipe recipe = recipes.getRecipe(recipeGroupId, id);
            return recipe == null ? 0.0D : recipe.getExperience();
        });
    }

    double collectUsedRecipeExperience(ToDoubleFunction<String> recipeExperience) {
        double total = 0.0D;
        synchronized (inventoryLock) {
            for (Map.Entry<String, Integer> entry : usedRecipeTracker.entrySet()) {
                int craftedAmount = entry.getValue();
                if (craftedAmount <= 0) continue;
                double experience = recipeExperience.applyAsDouble(entry.getKey());
                double earned = craftedAmount * experience;
                if (Double.isFinite(earned) && earned > 0.0D && Double.isFinite(total + earned)) total += earned;
            }
            usedRecipeTracker.clear();
        }
        syncWorldlyContainer();
        return total;
    }

    CompoundTag saveUsedRecipes() {
        CompoundTag recipes = new CompoundTag();
        synchronized (inventoryLock) {
            usedRecipeTracker.forEach(recipes::putInt);
        }
        return recipes;
    }

    void loadUsedRecipes(CompoundTag recipes) {
        synchronized (inventoryLock) {
            usedRecipeTracker.clear();
            if (recipes == null) return;
            for (String id : recipes.keySet()) {
                int count = recipes.getInt(id, 0);
                if (count > 0) usedRecipeTracker.put(id, count);
            }
        }
    }

    public void tryMovePendingToOutput() {
        tryMovePendingToOutput(false);
    }

    private void tryMovePendingToOutput(boolean forceSync) {
        boolean changed = false;
        synchronized (inventoryLock) {
            if (isInventoryLocked() || reservedOutputSlot >= 0) return;
            if (!hasAnyItem(layout.pendingOutputSlotsInternal())) {
                ItemStack previousContainer = mealContainerStack.getAndSet(null);
                if (previousContainer != null && !previousContainer.getType().isAir()) {
                    changed = true;
                }
            } else {
                for (int pendingSlot : layout.pendingOutputSlotsInternal()) {
                    ItemStack pending = inventory[pendingSlot];
                    if (pending == null || pending.getType().isAir()) {
                        continue;
                    }
                    int movableAmount = getMovablePendingAmount(pending);
                    if (movableAmount <= 0) {
                        continue;
                    }

                    ItemStack moving = splitItemFromSlot(pendingSlot, movableAmount);
                    addItemToSlots(layout.outputSlotsInternal(), moving);

                    ItemStack requiredContainer = mealContainerStack.get();
                    if (requiredContainer != null && !requiredContainer.getType().isAir()) {
                        consumeContainerAmount(requiredContainer, movableAmount);
                    }

                    if (pending.getAmount() <= 0) {
                        setSlot(pendingSlot, null);
                    }
                    changed = true;
                }
                if (!hasAnyItem(layout.pendingOutputSlotsInternal())) {
                    ItemStack previousContainer = mealContainerStack.getAndSet(null);
                    changed |= previousContainer != null && !previousContainer.getType().isAir();
                }
            }
        }
        if (forceSync || changed) syncWorldlyContainer();
    }

    private boolean storeCookedResult(ItemStack result, CookingPotRecipe recipe) {
        synchronized (inventoryLock) {
            if (!hasRoomForResult(recipe)) {
                return false;
            }
            if (!hasAnyItem(layout.pendingOutputSlotsInternal())) {
                mealContainerStack.set(recipe.needsContainer() ? copyOrNull(recipe.getContainer()) : null);
            }
            addItemToSlots(layout.pendingOutputSlotsInternal(), result);
            usedRecipeTracker.merge(recipe.getId(), 1, Integer::sum);
            // All serving uses the same capacity check and per-portion container debit.
            tryMovePendingToOutput(true);
            return true;
        }
    }

    public record ServingStatus(boolean missingContainer, boolean outputFull) {}

    /** Does not move portions, trigger recipe checks or expose inventory contents. */
    public ServingStatus servingStatus() {
        synchronized (inventoryLock) {
            for (int slot : layout.pendingOutputSlotsInternal()) {
                ItemStack pending = inventory[slot];
                if (pending == null || pending.isEmpty()) continue;
                ItemStack required = mealContainerStack.get();
                return new ServingStatus(required != null && !required.isEmpty()
                        && getAvailableContainerAmount(required) <= 0,
                        getAvailableSpace(layout.outputSlotsInternal(), pending) <= 0);
            }
            return new ServingStatus(false, false);
        }
    }

    private int getMovablePendingAmount(ItemStack pending) {
        ItemStack requiredContainer = mealContainerStack.get();
        int outputSpace = getAvailableSpace(layout.outputSlotsInternal(), pending);
        if (outputSpace <= 0) return 0;

        if (requiredContainer == null || requiredContainer.getType().isAir()) {
            return Math.min(pending.getAmount(), outputSpace);
        }

        int availableContainers = getAvailableContainerAmount(requiredContainer);
        if (availableContainers <= 0) return 0;
        return Math.min(pending.getAmount(), Math.min(outputSpace, availableContainers));
    }

    /** A meal without a required container can be served directly. */
    @ApiStatus.Internal
    public static boolean isSameContainer(ItemStack required, ItemStack provided) {
        return isSameContainer(required, provided, ItemUtils::getCustomItemId);
    }

    static boolean isSameContainer(ItemStack required, ItemStack provided, Function<ItemStack, String> customId) {
        if (required == null || required.getType().isAir()) return true;
        if (provided == null || provided.getType().isAir()) return false;
        if (required.isSimilar(provided)) return true;
        String requiredId = customId.apply(required);
        return requiredId != null && requiredId.equals(customId.apply(provided));
    }

    private int getAvailableContainerAmount(ItemStack requiredContainer) {
        if (requiredContainer == null || requiredContainer.getType().isAir()) {
            return Integer.MAX_VALUE;
        }
        int amount = 0;
        for (int slot : layout.containerSlotsInternal()) {
            ItemStack container = inventory[slot];
            if (isSameContainer(requiredContainer, container)) {
                amount += container.getAmount();
            }
        }
        return amount;
    }

    private void consumeContainerAmount(ItemStack requiredContainer, int amount) {
        if (amount <= 0) return;
        int remainingAmount = amount;
        for (int slot : layout.containerSlotsInternal()) {
            if (remainingAmount <= 0) {
                return;
            }
            ItemStack container = inventory[slot];
            if (container == null || container.getType().isAir()) {
                continue;
            }
            if (!isSameContainer(requiredContainer, container)) {
                continue;
            }
            int consumed = Math.min(remainingAmount, container.getAmount());
            int remaining = container.getAmount() - consumed;
            remainingAmount -= consumed;
            if (remaining > 0) {
                container.setAmount(remaining);
                bumpInventoryVersion();
            } else {
                setSlot(slot, null);
            }
        }
    }

    private boolean hasSpaceFor(int slot, ItemStack item) {
        return getAvailableSpace(slot, item) >= item.getAmount();
    }

    private boolean hasSpaceFor(int[] slots, ItemStack item) {
        return getAvailableSpace(slots, item) >= item.getAmount();
    }

    private int getAvailableSpace(int[] slots, ItemStack item) {
        if (slots == null || slots.length == 0 || item == null || item.getType().isAir()) {
            return 0;
        }
        int space = 0;
        for (int slot : slots) {
            space += getAvailableSpace(slot, item);
            if (space >= item.getAmount()) {
                return space;
            }
        }
        return space;
    }

    private int slotStackLimit(int slot, ItemStack item) {
        int itemMax = Math.max(1, item.getMaxStackSize());
        return layout.isPendingOutputSlot(slot) ? Math.max(64, itemMax) : itemMax;
    }

    private int getAvailableSpace(int slot, ItemStack item) {
        if (isInvalidSlot(slot) || item == null || item.getType().isAir()) {
            return 0;
        }
        ItemStack existing = inventory[slot];
        if (existing == null || existing.getType().isAir()) {
            return slotStackLimit(slot, item);
        }
        if (!isSimilarIgnoringStoredExperience(existing, item)) {
            return 0;
        }
        return Math.max(0, slotStackLimit(slot, existing) - existing.getAmount());
    }

    private void addItemToSlot(int slot, ItemStack item) {
        if (isInvalidSlot(slot)) {
            return;
        }
        if (item == null || item.getType().isAir()) {
            setSlot(slot, null);
            return;
        }

        ItemStack existing = inventory[slot];
        if (isSimilarIgnoringStoredExperience(existing, item)) {
            int maxStack = slotStackLimit(slot, existing);
            int merged = Math.min(maxStack, existing.getAmount() + item.getAmount());
            existing.setAmount(merged);
            bumpInventoryVersion();
            return;
        }

        setSlot(slot, item.clone());
    }

    private void addItemToSlots(int[] slots, ItemStack item) {
        if (item == null || item.getType().isAir() || slots == null || slots.length == 0) {
            return;
        }
        ItemStack pending = item.clone();

        for (int slot : slots) {
            if (pending.getAmount() <= 0) {
                return;
            }
            ItemStack existing = inventory[slot];
            if (existing == null || existing.getType().isAir() || !isSimilarIgnoringStoredExperience(existing, pending)) {
                continue;
            }
            int space = slotStackLimit(slot, existing) - existing.getAmount();
            if (space <= 0) {
                continue;
            }
            int moved = Math.min(space, pending.getAmount());
            ItemStack moving = pending.clone();
            moving.setAmount(moved);
            addItemToSlot(slot, moving);
            pending.setAmount(pending.getAmount() - moved);
        }

        for (int slot : slots) {
            if (pending.getAmount() <= 0) {
                return;
            }
            ItemStack existing = inventory[slot];
            if (existing != null && !existing.getType().isAir()) {
                continue;
            }
            int moved = Math.min(slotStackLimit(slot, pending), pending.getAmount());
            ItemStack moving = pending.clone();
            moving.setAmount(moved);
            addItemToSlot(slot, moving);
            pending.setAmount(pending.getAmount() - moved);
        }
    }

    private ItemStack splitItemFromSlot(int slot, int amount) {
        if (isInvalidSlot(slot)) {
            return null;
        }
        ItemStack source = inventory[slot];
        if (source == null || source.getAmount() <= 0) {
            return null;
        }
        ItemStack split = source.clone();
        split.setAmount(amount);

        int remainingAmount = source.getAmount() - amount;
        source.setAmount(remainingAmount);
        bumpInventoryVersion();

        return split;
    }

    private boolean isSimilarIgnoringStoredExperience(ItemStack first, ItemStack second) {
        if (first == null || second == null) {
            return false;
        }
        if (first.getType() != second.getType()) {
            return false;
        }
        if (first.isSimilar(second)) {
            return true;
        }

        String firstCustomId = ItemUtils.getCustomItemId(first);
        String secondCustomId = ItemUtils.getCustomItemId(second);
        if (firstCustomId != null || secondCustomId != null) {
            return firstCustomId != null && firstCustomId.equals(secondCustomId);
        }

        return first.isSimilar(second);
    }

    // Pure utility, cannot delegate to ItemUtils — ItemUtils' static initializer depends on
    // Bukkit Registry which isn't available in unit test environments.
    private static String normalizeBlank(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public void beginCookingRecipe(String recipeId) {
        synchronized (inventoryLock) {
            if (isDifferentDish(progressRecipeId.getAndSet(recipeId), recipeId)) {
                cookingProgress.set(0);
            }
        }
    }

    /** One tick publishes the dish, duration and progress together to saves. */
    public boolean advanceCooking(CookingPotRecipe recipe, int elapsedTicks) {
        boolean durationChanged = false;
        boolean complete;
        synchronized (inventoryLock) {
            if (recipe != null) {
                if (currentRecipe.get() != recipe) return false;
                beginCookingRecipe(recipe.getId());
                durationChanged = cookingDuration.getAndSet(recipe.getCookTime()) != recipe.getCookTime();
            }
            int progress = advanceOrDecayProgress(cookingProgress.get(), cookingDuration.get(),
                    elapsedTicks, recipe != null);
            cookingProgress.set(progress);
            complete = recipe != null && progress >= cookingDuration.get();
        }
        if (durationChanged) syncWorldlyContainer();
        return complete;
    }

    record Progress(String recipe, String group, int ticks, int duration) {}

    Progress progressSnapshot() {
        synchronized (inventoryLock) {
            return new Progress(progressRecipeId.get(), recipeGroupId, cookingProgress.get(), cookingDuration.get());
        }
    }

    void restoreProgress(Progress saved) {
        synchronized (inventoryLock) {
            boolean sameGroup = Objects.equals(recipeGroupId, saved.group());
            progressRecipeId.set(sameGroup ? saved.recipe() : null);
            cookingProgress.set(sameGroup && saved.recipe() != null ? Math.max(0, saved.ticks()) : 0);
            cookingDuration.set(saved.duration());
            currentRecipe.set(null);
            pendingCookStart.set(null);
            canCookVersion = -1;
        }
    }

    /** True when progress accumulated for cookedRecipeId must restart because matchedRecipeId differs. */
    static boolean isDifferentDish(String cookedRecipeId, String matchedRecipeId) {
        return cookedRecipeId != null && !cookedRecipeId.equals(matchedRecipeId);
    }

    /**
     * Advances cooking progress by elapsed ticks, capped at the duration.
     * Idle progress regresses by two per tick, including when heat or matching ingredients are absent.
     */
    public static int advanceOrDecayProgress(int progress, int duration, int elapsedTicks, boolean cooking) {
        if (elapsedTicks <= 0) {
            return progress;
        }
        if (cooking) {
            return (int) Math.min(Math.max(duration, 0), (long) progress + elapsedTicks);
        }
        return (int) Math.max(0L, progress - elapsedTicks * 2L);
    }

    public int getProgressPercent() {
        int duration = cookingDuration.get();
        if (duration <= 0) return 0;
        return (int) Math.min(100, cookingProgress.get() * 100L / duration);
    }

    public int getCookingProgress() {
        return cookingProgress.get();
    }

    public void setCookingProgress(int progress) {
        // progress is a transient counter incremented every tick. Marking this block entity dirty on every change
        // would cause every cooking pot to re-serialize its chunk every tick
        // (defeating "save only changed chunks"). The live value is still persisted by saveData()
        // on chunk save/unload, while meaningful state changes (ingredients/output) are what mark it dirty.
        synchronized (inventoryLock) {
            cookingProgress.set(progress);
        }
    }

    public int getCookingDuration() {
        return cookingDuration.get();
    }

    public void setCookingDuration(int duration) {
        int previous;
        synchronized (inventoryLock) {
            previous = this.cookingDuration.getAndSet(duration);
        }
        if (previous != duration) {
            syncWorldlyContainer();
        }
    }

    public boolean hasHeatSource() {
        return hasHeatSource.get();
    }

    public void setHasHeatSource(boolean heatSource) {
        hasHeatSource.set(heatSource);
    }

    public int getRemainingTime() {
        return Math.max(0, cookingDuration.get() - cookingProgress.get());
    }

    public CookingPotRecipe getCurrentRecipe() {
        return currentRecipe.get();
    }

    public String debugInputSummary() {
        synchronized (inventoryLock) {
            List<String> parts = new ArrayList<>();
            for (int slot : layout.inputSlotsInternal()) {
                ItemStack item = inventory[slot];
                if (item != null && !item.getType().isAir()) {
                    parts.add(slot + "=" + ItemUtils.resolveItemId(item) + "x" + item.getAmount());
                }
            }
            ItemStack container = getContainerItemInternal();
            if (container != null && !container.getType().isAir()) {
                parts.add("container=" + ItemUtils.resolveItemId(container) + "x" + container.getAmount());
            }
            return parts.isEmpty() ? "empty" : String.join(",", parts);
        }
    }

    public record TakenMeal(ItemStack item, double experience) {
        private static TakenMeal from(ItemStack splitItem) {
            if (splitItem == null) {
                return null;
            }
            return new TakenMeal(splitItem, 0.0D);
        }

        public TakenMeal {
            item = item == null ? null : item.clone();
        }

        @Override
        public ItemStack item() {
            return item == null ? null : item.clone();
        }
    }
}
