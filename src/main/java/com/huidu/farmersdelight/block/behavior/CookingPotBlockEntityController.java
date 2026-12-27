package com.huidu.farmersdelight.block.behavior;

import com.huidu.farmersdelight.api.util.PerformanceProbe;
import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.compat.ce.CeItemInterop;
import com.huidu.farmersdelight.manager.TickManager;
import com.huidu.farmersdelight.storage.PackedCarrierCodec;
import com.huidu.farmersdelight.util.BlockPosKey;
import com.huidu.farmersdelight.util.Constants;
import com.huidu.farmersdelight.util.CustomBlockUtils;
import net.momirealms.craftengine.bukkit.item.BukkitItemManager;
import com.huidu.farmersdelight.util.ItemUtils;
import net.momirealms.craftengine.bukkit.world.BukkitContainer;
import net.momirealms.craftengine.core.block.entity.BlockEntity;
import net.momirealms.craftengine.core.block.entity.BlockEntityController;
import net.momirealms.craftengine.core.entity.player.Player;
import net.momirealms.craftengine.core.item.Item;
import net.momirealms.craftengine.core.item.component.DataComponentKeys;
import net.momirealms.craftengine.core.plugin.CraftEngine;
import net.momirealms.craftengine.core.util.Direction;
import net.momirealms.craftengine.core.util.VersionHelper;
import net.momirealms.craftengine.core.world.WorldPosition;
import net.momirealms.craftengine.core.world.Container;
import net.momirealms.craftengine.core.world.WorldlyContainer;
import net.momirealms.craftengine.libraries.nbt.ByteTag;
import net.momirealms.craftengine.libraries.nbt.CompoundTag;
import net.momirealms.craftengine.libraries.nbt.ListTag;
import net.momirealms.craftengine.libraries.nbt.Tag;
import net.momirealms.craftengine.proxy.bukkit.craftbukkit.inventory.CraftInventoryProxy;
import org.bukkit.World;
import org.bukkit.entity.HumanEntity;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.List;
import java.util.function.BiFunction;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public final class CookingPotBlockEntityController extends BlockEntityController implements BukkitContainer, WorldlyContainer, InventoryHolder {

    private static final String DATA_VERSION = "data_version";
    private static final String ITEMS = "items";
    private static final String LAYOUT = "slot_layout";
    private static final String COOKING_PROGRESS = "cooking_progress";
    private static final String COOKING_DURATION = "cooking_duration";
    private static final String PROGRESS_RECIPE = "progress_recipe";
    private static final String PROGRESS_GROUP = "progress_group";
    private static final String MEAL_CONTAINER = "meal_container";
    private static final String RECIPES_USED = "recipes_used";

    private final FarmersDelightPlugin plugin;
    private final CookingPotBlockBehavior behavior;
    private final CookingPotLayout layout;
    private final Item[] items;
    private final boolean[] dirtySlots;
    // The entity value each slot's shadow was last read from (refreshFromEntity).
    private final ItemStack[] entityBaseline;
    // Original Bukkit ItemStacks for non-CE items (e.g. MMOItems), preserved through CE wrap/unwrap.
    private final ItemStack[] nonCeOriginal;
    private final Object container;
    private final Inventory inventory;
    private ItemStack mealContainer;
    private CookingPotBlockEntity.Progress progress = new CookingPotBlockEntity.Progress(null, null, 0, 200);
    // A retained container must not extract from a replacement pot at the same coordinates.
    private volatile CookingPotBlockEntity shadowOwner;
    private int maxStackSize = 99;
    private boolean allSlotsDirty;
    // CE may reuse this controller without calling loadCustomData on a quick reload.
    private final AtomicReference<CompoundTag> pendingData = new AtomicReference<>();
    private final AtomicBoolean applyingPendingLoad = new AtomicBoolean();
    private final BlockPosKey posKey;

    public CookingPotBlockEntityController(FarmersDelightPlugin plugin, BlockEntity blockEntity, CookingPotBlockBehavior behavior) {
        super(blockEntity);
        this.plugin = plugin;
        this.posKey = new BlockPosKey(blockEntity.pos);
        this.behavior = behavior;
        this.layout = behavior != null ? behavior.getLayout() : CookingPotLayout.DEFAULT;
        this.items = new Item[this.layout.size()];
        this.dirtySlots = new boolean[this.layout.size()];
        this.entityBaseline = new ItemStack[this.layout.size()];
        this.nonCeOriginal = new ItemStack[this.layout.size()];
        Arrays.fill(this.items, Item.empty());
        this.container = CraftEngine.instance().platform().createContainer(this);
        this.inventory = CraftInventoryProxy.INSTANCE.newInstance(this.container);
    }

    boolean acceptsLayout(CookingPotLayout candidate) {
        return layout.equals(candidate);
    }

    // Called under the entity lock. An unflushed hopper edit must never be overwritten by a refill.
    boolean acceptsRecipeFill(CookingPotBlockEntity entity, ItemStack[] next) {
        if (entity.isInventoryLocked() || pendingData.get() != null || applyingPendingLoad.get() || hasDirtySlots()
                || !acceptsLayout(entity.getLayout()) || next.length != items.length
                || (shadowOwner != null && shadowOwner != entity)) return false;
        ItemStack[] current = entity.getInventoryInternal();
        for (int i = 0; i < next.length; i++) {
            if (shadowOwner != null && !itemStacksEqual(toBukkitPreserving(i), entityBaseline[i])) return false;
            if (isEmpty(next[i]) || itemStacksEqual(current[i], next[i])) continue;
            Item candidate = CeItemInterop.normalize(BukkitItemManager.instance().wrap(next[i].clone()));
            Direction face = layout.isInputSlot(i) ? Direction.UP : Direction.NORTH;
            if (candidate.isEmpty() || !canPlaceItemThroughFace(i, candidate, face)
                    || next[i].getAmount() > Math.min(maxStackSize, candidate.maxStackSize())) return false;
        }
        return true;
    }

    public Object container() {
        return this.container;
    }

    @Override
    public void saveCustomData(CompoundTag tag) {
        // Never rehydrate pending data here: doing so may synchronously request the chunk CraftEngine is
        // currently serializing. Reading the plugin entity from its already-loaded map does not load a chunk.
        CompoundTag data = pendingData.get();
        if (data == null) {
            try (PerformanceProbe.Sample ignored = PerformanceProbe.begin(PerformanceProbe.Operation.SERIALIZATION)) {
                CookingPotBlockEntity entity = getEntityIfLoaded();
                if (entity != null) {
                    data = saveData(entity);
                } else {
                    data = pendingData.get();
                    if (data == null) data = saveSnapshotData();
                }
            }
        }
        tag.put(this.behavior.getCustomDataKey(), data);
    }

    public static CompoundTag saveData(CookingPotBlockEntity entity) {
        return saveData(entity, false);
    }

    private static CompoundTag saveData(CookingPotBlockEntity entity, boolean skipEmpty) {
        Snapshot snapshot;
        PerformanceProbe.Sample wait = PerformanceProbe.begin(PerformanceProbe.Operation.SERIALIZATION_LOCK);
        synchronized (entity.getLock()) {
            if (wait != null) wait.close();
            if (entity.isInventoryLocked()) return entity.preservedInventory();
            if (skipEmpty && !entity.hasStoredContents()) return null;
            snapshot = snapshotLocked(entity, false);
        }
        return encode(snapshot);
    }

    /** Forced removal also archives an unreadable batch whose live slots are empty. */
    static CompoundTag saveDataForRemoval(CookingPotBlockEntity entity) {
        return saveData(entity, true);
    }

    /** Pending portions still owe containers. Ingredients and their progress stay out of this item. */
    public static CompoundTag savePendingMealData(CookingPotBlockEntity entity) {
        return encode(snapshot(entity, true));
    }

    record Snapshot(CookingPotLayout layout, ItemStack[] items, CompoundTag recipes,
                    CookingPotBlockEntity.Progress progress, ItemStack container) {}

    static Snapshot snapshot(CookingPotBlockEntity entity, boolean pendingOnly) {
        PerformanceProbe.Sample wait = PerformanceProbe.begin(PerformanceProbe.Operation.SERIALIZATION_LOCK);
        synchronized (entity.getLock()) {
            if (wait != null) wait.close();
            return snapshotLocked(entity, pendingOnly);
        }
    }

    private static Snapshot snapshotLocked(CookingPotBlockEntity entity, boolean pendingOnly) {
        CookingPotLayout layout = entity.getLayout();
        ItemStack[] items;
        if (pendingOnly) {
            items = new ItemStack[layout.size()];
            for (int slot : layout.pendingOutputSlotsInternal()) {
                items[slot] = entity.getInventorySlot(slot);
            }
        } else {
            items = entity.getInventory();
        }
        return new Snapshot(layout, items, pendingOnly ? null : entity.saveUsedRecipes(),
                pendingOnly ? new CookingPotBlockEntity.Progress(null, null, 0, entity.getCookingDuration())
                        : entity.progressSnapshot(), entity.getMealContainer());
    }

    private static CompoundTag encode(Snapshot snapshot) {
        CompoundTag data = new CompoundTag();
        data.putInt(DATA_VERSION, VersionHelper.WORLD_VERSION);
        saveLayout(data, snapshot.layout());
        data.put(ITEMS, ItemUtils.saveBukkitItemsAsListTag(snapshot.items()));
        if (snapshot.recipes() != null) data.put(RECIPES_USED, snapshot.recipes());
        saveProgress(data, snapshot.progress());
        ItemStack container = snapshot.container();
        if (container != null && !container.getType().isAir()) {
            Tag tag = ItemUtils.saveBukkitItemAsTag(container);
            if (tag != null) data.put(MEAL_CONTAINER, tag);
        }
        return data;
    }

    static void saveProgress(CompoundTag data, CookingPotBlockEntity.Progress progress) {
        data.putInt(COOKING_PROGRESS, progress.ticks());
        data.putInt(COOKING_DURATION, progress.duration());
        if (progress.ticks() > 0 && progress.recipe() != null) {
            data.putString(PROGRESS_RECIPE, progress.recipe());
            if (progress.group() != null) data.putString(PROGRESS_GROUP, progress.group());
        }
    }

    static CookingPotBlockEntity.Progress readProgress(CompoundTag data) {
        String recipe = data.getString(PROGRESS_RECIPE, "");
        String group = data.getString(PROGRESS_GROUP, "");
        return new CookingPotBlockEntity.Progress(recipe.isBlank() ? null : recipe, group.isBlank() ? null : group,
                data.getInt(COOKING_PROGRESS, 0), data.getInt(COOKING_DURATION, 200));
    }

    @Override
    public void loadCustomData(CompoundTag tag) {
        CompoundTag data = tag.getCompound(this.behavior.getCustomDataKey());
        if (data == null) return;
        queueLoadData(data);
    }

    @Override
    public void loadCustomDataFromItem(Item item) {
        CompoundTag data = getPackedDataFromItem(item);
        if (data == null) return;
        queueLoadData(data);
    }

    public void loadPendingDataIfReady() {
        if (pendingData.get() == null || !applyingPendingLoad.compareAndSet(false, true)) return;
        try {
            CompoundTag data = pendingData.get();
            if (data != null && loadData(data)) pendingData.compareAndSet(data, null);
        } finally {
            applyingPendingLoad.set(false);
        }
    }

    public void passivate(CookingPotBlockEntity entity) {
        if (entity == null) {
            return;
        }
        refreshFromEntity(entity);
        pendingData.set(saveData(entity));
        shadowOwner = null;
        CustomBlockUtils.markBlockEntityDirty(this.blockEntity);
    }

    private CompoundTag getPackedDataFromItem(Item item) {
        return PackedCarrierCodec.read(item, DataComponentKeys.CUSTOM_DATA, this.behavior.getCustomDataKey());
    }

    public static void loadDataIntoEntity(CookingPotBlockEntity entity, CompoundTag data) {
        if (entity != null && data != null) loadDataIntoEntity(entity, data, ItemUtils::parseStoredItem);
    }

    // A partially decoded batch cannot be published: the missing slot could be the required serving container.
    static void loadDataIntoEntity(CookingPotBlockEntity entity, CompoundTag data,
                                   BiFunction<Tag, Integer, ItemStack> decoder) {
        CookingPotLayout layout = readLayout(data, entity.getLayout());
        int version = data.getInt(DATA_VERSION, -1);
        ItemStack[] items = layout == null ? null : new ItemStack[layout.size()];
        ItemStack container = null;
        try {
            if (layout == null) throw new IllegalArgumentException("slot_layout");
            Tag raw = data.get(ITEMS);
            if (raw != null) {
                if (!(raw instanceof ListTag list) || list.size() > items.length) {
                    throw new IllegalArgumentException(ITEMS);
                }
                for (int i = 0; i < list.size(); i++) {
                    CompoundTag entry = list.getCompound(i);
                    int slot = entry == null ? -1 : entry.getInt("slot", -1);
                    if (slot < 0 || slot >= items.length || items[slot] != null) {
                        throw new IllegalArgumentException("slot " + slot);
                    }
                    items[slot] = StoredStationItem.requireStoredItem(entry, version, decoder);
                }
            }
            Tag required = data.get(MEAL_CONTAINER);
            if (required != null) container = StoredStationItem.requireStoredItem(required, version, decoder);
        } catch (RuntimeException failure) {
            entity.preserveInventory(data);
            StoredStationItem.warnLockedInventory("cooking_pot", entity.getWorld(), entity.getPosKey(), version, failure);
            return;
        }
        entity.restoreInventory(layout, items, data.getCompound(RECIPES_USED), readProgress(data), container);
    }

    static void saveLayout(CompoundTag data, CookingPotLayout layout) {
        CompoundTag tag = new CompoundTag();
        tag.putBoolean("default", layout.isDefault());
        tag.putInt("input", layout.inputSlotsInternal().length);
        tag.putInt("pending", layout.pendingOutputSlotsInternal().length);
        tag.putInt("output", layout.outputSlotsInternal().length);
        tag.putInt("container", layout.containerSlotsInternal().length);
        data.put(LAYOUT, tag);
    }

    /** Only legacy records without a layout inherit the current configuration. Null means unsafe to interpret. */
    public static CookingPotLayout readLayout(CompoundTag data, CookingPotLayout current) {
        Tag raw = data.get(LAYOUT);
        if (raw == null) return current;
        // Default and custom layouts with the same counts can give a slot different meanings.
        if (!(raw instanceof CompoundTag tag) || !(tag.get("default") instanceof ByteTag flag)
                || (flag.getAsByte() != 0 && flag.getAsByte() != 1)) return null;
        int input = tag.getInt("input");
        int pending = tag.getInt("pending");
        int output = tag.getInt("output");
        int container = tag.getInt("container", -1);
        if (input < 1 || pending < 1 || output < 1 || container < 0
                || (long) input + pending + output + container > CookingPotLayout.MAX_SLOTS) {
            return null;
        }
        if (tag.getBoolean("default")) {
            CookingPotLayout defaults = CookingPotLayout.DEFAULT;
            return input == defaults.inputSlotsInternal().length && pending == defaults.pendingOutputSlotsInternal().length
                    && output == defaults.outputSlotsInternal().length && container == defaults.containerSlotsInternal().length
                    ? defaults : null;
        }
        return CookingPotLayout.custom(input, pending, output, container);
    }

    private void queueLoadData(CompoundTag data) {
        // Freshly deserialized/item-packed data is authoritative; discard any stale passivation snapshot.
        pendingData.set(data);
        loadPendingDataIfReady();
    }

    private boolean loadData(CompoundTag data) {
        World world = getBukkitWorld();
        if (world == null) return false;

        CookingPotBlockEntity entity = CookingPotBlockBehavior.getOrCreateBlockEntity(posKey.toLocation(world));
        if (entity == null) return false;

        loadDataIntoEntity(entity, data);
        // The tick manager only unregisters a pot once it has no contents AND no progress, as an empty pot can
        // still be mid-cook. Registering on contents alone left a pot reloaded with progress but no ingredients
        // out of the tick loop, freezing its progress bar until the block was interacted with.
        if (entity.hasStoredContents() || entity.getCookingProgress() > 0) {
            if (plugin != null && plugin.getTickManager() != null) {
                plugin.getTickManager().markActive(world, posKey, TickManager.BlockType.COOKING_POT);
            }
        }
        refreshFromEntity(entity);
        return true;
    }

    void refreshFromEntity(CookingPotBlockEntity entity) {
        synchronized (entity.getLock()) {
            refreshLocked(entity);
        }
    }

    private void refreshLocked(CookingPotBlockEntity entity) {
        if (shadowOwner != entity) {
            clearDirtySlots();
            shadowOwner = entity;
        }
        if (entity.isInventoryLocked() || !this.layout.equals(entity.getLayout())) {
            Arrays.fill(this.items, Item.empty());
            Arrays.fill(this.entityBaseline, null);
            Arrays.fill(this.nonCeOriginal, null);
            clearDirtySlots();
            return;
        }
        boolean hasDirtySlots = hasDirtySlots();
        for (int i = 0; i < this.items.length; i++) {
            if (hasDirtySlots && (this.allSlotsDirty || this.dirtySlots[i])) {
                continue;
            }
            ItemStack entitySlot = entity.getInventorySlot(i);
            if (isEmptyBukkitSlot(entitySlot)) {
                this.items[i] = Item.empty();
                this.nonCeOriginal[i] = null;
                this.entityBaseline[i] = null;
                continue;
            }
            this.items[i] = CeItemInterop.normalize(BukkitItemManager.instance().wrap(entitySlot));
            this.nonCeOriginal[i] = ItemUtils.isCustomItem(entitySlot) ? null : entitySlot.clone();
            // getInventorySlot returns a fresh copy, so this baseline remains stable when setInventorySlot
            // writes later; writeToEntity compares the entity slot against this baseline.
            this.entityBaseline[i] = entitySlot;
        }
        if (!hasDirtySlots) {
            this.progress = entity.progressSnapshot();
            this.mealContainer = entity.getMealContainer();
        }
    }

    static boolean isEmptyBukkitSlot(ItemStack item) {
        return item == null || item.isEmpty();
    }

    public void setChangedFromEntity(CookingPotBlockEntity entity) {
        if (entity != null) {
            refreshFromEntity(entity);
        }
        CustomBlockUtils.markBlockEntityDirty(this.blockEntity);
    }

    private CompoundTag saveSnapshotData() {
        ItemStack[] bukkitItems = new ItemStack[items.length];
        for (int i = 0; i < items.length; i++) bukkitItems[i] = toBukkitPreserving(i);
        return encode(new Snapshot(layout, bukkitItems, null, progress, mealContainer));
    }

    private CookingPotBlockEntity getEntityIfLoaded() {
        World world = getBukkitWorld();
        if (world == null) return null;
        return CookingPotBlockBehavior.getBlockEntity(world, posKey);
    }

    private void writeToEntity() {
        CookingPotBlockEntity entity = shadowOwner;
        if (entity == null) return;
        World world = getBukkitWorld();
        if (world == null) return;

        synchronized (entity.getLock()) {
            if (entity != shadowOwner || CookingPotBlockBehavior.getBlockEntity(world, posKey) != entity) return;
            if (entity.isInventoryLocked() || !this.layout.equals(entity.getLayout())) {
                refreshFromEntity(entity);
                return;
            }
            for (int i = 0; i < this.items.length; i++) {
                if (entity.isOutputReserved(i)) continue;
                boolean slotDirty = this.allSlotsDirty || this.dirtySlots[i];
                ItemStack entityNow = entity.getInventorySlot(i);
                // Non-dirty slot with no local change: nothing to write.
                if (!slotDirty && itemStacksEqual(toBukkitPreserving(i), entityNow)) {
                    continue;
                }
                // A local change is pending: a hopper setItem/removeItem (dirty slot) or a hopper in-place grow
                // (non-dirty, grows getItem without marking dirty). Commit it, but never clobber a concurrent entity
                // write.
                if (!itemStacksEqual(this.entityBaseline[i], entityNow)) {
                    if (isEmptyBukkitSlot(entityNow)) {
                        this.items[i] = Item.empty();
                        this.nonCeOriginal[i] = null;
                        this.entityBaseline[i] = null;
                    } else {
                        this.items[i] = CeItemInterop.normalize(BukkitItemManager.instance().wrap(entityNow));
                        this.nonCeOriginal[i] = ItemUtils.isCustomItem(entityNow) ? null : entityNow.clone();
                        this.entityBaseline[i] = entityNow;
                    }
                    continue;
                }
                entity.setInventorySlotInternal(i, toBukkitPreserving(i));
            }
            clearDirtySlots();
        }
        entity.tryMovePendingToOutput();
        refreshFromEntity(entity);

        if (plugin != null && plugin.getTickManager() != null && entity.hasStoredContents()) {
            plugin.getTickManager().markActive(world, posKey, TickManager.BlockType.COOKING_POT);
        }

        CustomBlockUtils.markBlockEntityDirty(this.blockEntity);
    }

    private ItemStack toBukkitPreserving(int slot) {
        if (this.nonCeOriginal[slot] != null) {
            return adjustCount(this.nonCeOriginal[slot], this.items[slot]);
        }
        return CeItemInterop.asBukkitStack(this.items[slot]);
    }

    private static ItemStack adjustCount(ItemStack original, Item ceItem) {
        if (original == null || ceItem == null || ceItem.isEmpty()) return null;
        int ceCount = ceItem.count();
        if (ceCount <= 0) return null;
        ItemStack result = original.clone();
        result.setAmount(ceCount);
        return result;
    }

    private static boolean itemStacksEqual(ItemStack a, ItemStack b) {
        boolean aEmpty = a == null || a.getType().isAir();
        boolean bEmpty = b == null || b.getType().isAir();
        if (aEmpty || bEmpty) {
            return aEmpty && bEmpty;
        }
        return a.equals(b);
    }

    public ItemStack insertStackThroughFace(ItemStack stack, Direction direction) {
        return insertStackThroughFace(stack, direction, false);
    }

    public ItemStack insertStackThroughFace(ItemStack stack, Direction direction, boolean preferEmptySlots) {
        if (stack == null || stack.getType().isAir()) {
            return null;
        }
        ItemStack pending = stack.clone();
        int[] slots = getSlotsForFace(direction);
        if (preferEmptySlots) {
            // Recipe filling supplies one item at a time; choose the least-filled compatible
            // slot so repeated inserts stay balanced instead of piling into the first slot.
            while (pending != null && !pending.getType().isAir() && pending.getAmount() > 0) {
                int target = findLeastFilledSlot(slots, pending, direction);
                if (target < 0) {
                    break;
                }
                ItemStack one = pending.clone();
                one.setAmount(1);
                ItemStack remainder = insertBukkitStackIntoControllerSlot(target, one);
                if (remainder != null && !remainder.getType().isAir()) {
                    break;
                }
                pending.setAmount(pending.getAmount() - 1);
            }
            if (pending == null || pending.getType().isAir() || pending.getAmount() <= 0) {
                setChanged();
                return null;
            }
            if (pending.getAmount() != stack.getAmount()) {
                setChanged();
            }
            return pending;
        }
        for (int slot : slots) {
            if (pending.getAmount() <= 0) {
                break;
            }
            if (!isValidSlot(slot)) {
                continue;
            }
            Item pendingItem = CeItemInterop.normalize(BukkitItemManager.instance().wrap(pending));
            if (pendingItem.isEmpty() || !canPlaceItemThroughFace(slot, pendingItem, direction)) {
                continue;
            }
            pending = insertBukkitStackIntoControllerSlot(slot, pending);
            if (pending == null || pending.getType().isAir()) {
                setChanged();
                return null;
            }
        }
        if (pending.getAmount() != stack.getAmount()) {
            setChanged();
        }
        return pending;
    }

    private int findLeastFilledSlot(int[] slots, ItemStack stack, Direction direction) {
        int target = -1;
        int amount = Integer.MAX_VALUE;
        Item candidate = CeItemInterop.normalize(BukkitItemManager.instance().wrap(stack));
        for (int slot : slots) {
            if (!isValidSlot(slot) || !canPlaceItemThroughFace(slot, candidate, direction)) {
                continue;
            }
            ItemStack existing = toBukkitPreserving(slot);
            if (!isEmpty(existing) && (!existing.isSimilar(stack)
                    || existing.getAmount() >= Math.min(maxStackSize, existing.getMaxStackSize()))) {
                continue;
            }
            int count = isEmpty(existing) ? 0 : existing.getAmount();
            if (count < amount) {
                amount = count;
                target = slot;
            }
        }
        return target;
    }

    private static boolean isEmpty(ItemStack item) {
        return item == null || item.getType().isAir() || item.getAmount() <= 0;
    }

    private ItemStack insertBukkitStackIntoControllerSlot(int slot, ItemStack stack) {
        ItemStack existing = toBukkitPreserving(slot);
        ItemStack pending = stack.clone();
        if (existing == null || existing.getType().isAir()) {
            int moved = Math.min(pending.getAmount(), Math.min(pending.getMaxStackSize(), this.maxStackSize));
            ItemStack placed = pending.clone();
            placed.setAmount(moved);
            setItem(slot, BukkitItemManager.instance().wrap(placed));
            this.nonCeOriginal[slot] = ItemUtils.isCustomItem(placed) ? null : placed.clone();
            pending.setAmount(pending.getAmount() - moved);
            return pending.getAmount() <= 0 ? null : pending;
        }

        if (!existing.isSimilar(pending)) {
            return pending;
        }

        int maxStack = Math.min(existing.getMaxStackSize(), this.maxStackSize);
        int space = maxStack - existing.getAmount();
        if (space <= 0) {
            return pending;
        }

        int moved = Math.min(space, pending.getAmount());
        existing.setAmount(existing.getAmount() + moved);
        setItem(slot, BukkitItemManager.instance().wrap(existing));
        pending.setAmount(pending.getAmount() - moved);
        return pending.getAmount() <= 0 ? null : pending;
    }

    @Override
    public void onOpen(HumanEntity player) {
    }

    @Override
    public void onClose(HumanEntity player) {
    }

    @Override
    public List<HumanEntity> getViewers() {
        return List.of();
    }

    @Override
    public InventoryHolder getOwner() {
        return this;
    }

    @Override
    public @NotNull Inventory getInventory() {
        return this.inventory;
    }

    @Override
    public int containerSize() {
        return this.items.length;
    }

    @Override
    public boolean isEmpty() {
        for (Item item : this.items) {
            if (item != null && !item.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    @Override
    public Item getItem(int slot) {
        if (!isValidSlot(slot)) {
            return Item.empty();
        }
        // Live shadow, no per-call refresh: re-pulling would overwrite a hopper's in-place grow
        // before setChanged() persists it (losing items). The shadow stays current via getContainer + the cooking pot tick.
        return this.items[slot];
    }

    @Override
    public Item removeItem(int slot, int count) {
        if (!isValidSlot(slot) || count <= 0) return Item.empty();
        CookingPotBlockEntity entity = shadowOwner;
        if (entity == null) return Item.empty();
        Item result;
        synchronized (entity.getLock()) {
            Item item = items[slot];
            if (entity != shadowOwner || getEntityIfLoaded() != entity
                    || !layout.equals(entity.getLayout()) || dirtySlots[slot]
                    || item == null || item.isEmpty()) return Item.empty();
            int amount = Math.min(item.count(), count);
            result = item.copyWithCount(amount);
            if (!entity.removeForAutomation(slot, entityBaseline[slot], CeItemInterop.asBukkitStack(item), amount)) {
                refreshLocked(entity);
                return Item.empty();
            }
            refreshLocked(entity);
        }
        // A hopper may put the item back before setChanged confirms the transfer.
        entity.syncWorldlyContainer();
        return result;
    }

    @Override
    public Item removeItemNoUpdate(int slot) {
        return removeItem(slot, Integer.MAX_VALUE);
    }

    @Override
    public void setItem(int slot, Item item) {
        if (!isValidSlot(slot)) {
            return;
        }
        this.items[slot] = CeItemInterop.normalize(item);
        // A third-party/automation write must not keep the previous non-CE stack as the write-back template:
        // toBukkitPreserving would otherwise return the old item for a different item in this slot.
        refreshNonCeOriginal(slot);
        if (!this.items[slot].isEmpty()) {
            int cappedStackSize = Math.min(this.maxStackSize, this.items[slot].maxStackSize());
            if (this.items[slot].count() > cappedStackSize) {
                this.items[slot].count(cappedStackSize);
            }
        }
        markDirty(slot);
    }

    private void refreshNonCeOriginal(int slot) {
        if (this.items[slot].isEmpty()) {
            this.nonCeOriginal[slot] = null;
            return;
        }
        ItemStack bukkit = CeItemInterop.asBukkitStack(this.items[slot]);
        this.nonCeOriginal[slot] = bukkit == null || ItemUtils.isCustomItem(bukkit) ? null : bukkit.clone();
    }

    @Override
    public int maxStackSize() {
        return this.maxStackSize;
    }

    @Override
    public void setChanged() {
        writeToEntity();
    }

    @Override
    public boolean stillValid(Player player) {
        WorldPosition position = this.position();
        return position != null && player.canInteractPoint(position.toVec3d(), player.getCachedInteractionRange());
    }

    @Override
    public List<Item> contents() {
        // See getItem: the shadow is kept current by getContainer / the cooking pot tick, so no per-call refresh is needed.
        return Arrays.asList(this.items);
    }

    @Override
    public void setMaxStackSize(int size) {
        this.maxStackSize = Math.max(1, size);
    }

    @Override
    public WorldPosition position() {
        if (this.blockEntity.world == null || this.blockEntity.world.world == null) {
            return null;
        }
        return new WorldPosition(this.blockEntity.world.world, this.blockEntity.pos.x(), this.blockEntity.pos.y(), this.blockEntity.pos.z());
    }

    @Override
    public void clearContent() {
        if (unavailable()) return;
        Arrays.fill(this.items, Item.empty());
        Arrays.fill(this.nonCeOriginal, null);
        this.mealContainer = null;
        this.progress = new CookingPotBlockEntity.Progress(null, null, 0, 200);
        this.allSlotsDirty = true;
        Arrays.fill(this.dirtySlots, true);
        setChanged();
    }

    private void markDirty(int slot) {
        if (isValidSlot(slot)) {
            this.dirtySlots[slot] = true;
        }
    }

    private boolean hasDirtySlots() {
        if (this.allSlotsDirty) {
            return true;
        }
        for (boolean dirty : this.dirtySlots) {
            if (dirty) {
                return true;
            }
        }
        return false;
    }

    private void clearDirtySlots() {
        this.allSlotsDirty = false;
        Arrays.fill(this.dirtySlots, false);
    }

    @Override
    public boolean canPlaceItem(int slot, Item item) {
        return isValidSlot(slot) && (layout.isInputSlot(slot) || layout.isContainerSlot(slot))
                && !isNestingHazard(item);
    }

    private boolean isNestingHazard(Item item) {
        if (item == null || item.isEmpty()) {
            return false;
        }
        if (item.id() != null && Constants.BLOCK_COOKING_POT.equals(item.id().toString())) {
            return true;
        }
        // A stored inventory in any form: CE/FD block-entity containers (block_entity_data), vanilla shulker
        // boxes (minecraft:container) and bundles (minecraft:bundle_contents). Nesting any of these into the pot
        // lets its payload be grown recursively into an NBT bomb.
        return CustomBlockUtils.getComponentCompound(item, DataComponentKeys.BLOCK_ENTITY_DATA) != null
                || item.hasComponent(DataComponentKeys.CONTAINER)
                || item.hasComponent(DataComponentKeys.BUNDLE_CONTENTS);
    }

    // CE 26.12 narrows the destination from Object to Container. Both descriptors must enforce the same policy.
    public boolean canTakeItem(Container into, int slot, Item item) {
        return canTakeItem((Object) into, slot, item);
    }

    public boolean canTakeItem(Object into, int slot, Item item) {
        return !unavailable() && layout.isOutputSlot(slot) && !reserved(slot);
    }

    private boolean reserved(int slot) {
        CookingPotBlockEntity entity = shadowOwner;
        return entity != null && entity.isOutputReserved(slot);
    }

    @Override
    public int[] getSlotsForFace(Direction direction) {
        if (direction == Direction.UP) {
            return layout.inputSlotsInternal();
        }
        int[] containers = layout.containerSlotsInternal();
        int[] outputs = layout.outputSlotsInternal();
        int[] slots = new int[containers.length + outputs.length];
        System.arraycopy(containers, 0, slots, 0, containers.length);
        System.arraycopy(outputs, 0, slots, containers.length, outputs.length);
        return slots;
    }

    @Override
    public boolean canPlaceItemThroughFace(int slot, Item stack, Direction direction) {
        if (unavailable() || isNestingHazard(stack)) {
            return false;
        }
        return direction == Direction.UP ? layout.isInputSlot(slot) : layout.isContainerSlot(slot);
    }

    @Override
    public boolean canTakeItemThroughFace(int slot, Item stack, Direction direction) {
        return !unavailable() && (direction == Direction.UP ? layout.isInputSlot(slot) : layout.isOutputSlot(slot) && !reserved(slot));
    }

    private boolean unavailable() {
        CookingPotBlockEntity owner = shadowOwner;
        return pendingData.get() != null || applyingPendingLoad.get() || (owner != null && owner.isInventoryLocked());
    }

    private boolean isValidSlot(int slot) {
        return slot >= 0 && slot < this.items.length && !unavailable();
    }

    private World getBukkitWorld() {
        return CustomBlockUtils.getBukkitWorld(this.blockEntity);
    }
}
