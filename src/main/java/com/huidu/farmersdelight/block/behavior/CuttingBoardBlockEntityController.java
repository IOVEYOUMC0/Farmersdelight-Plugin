package com.huidu.farmersdelight.block.behavior;

import com.huidu.farmersdelight.api.util.PerformanceProbe;
import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.compat.ce.CeItemInterop;
import com.huidu.farmersdelight.util.BlockPosKey;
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
import net.momirealms.craftengine.libraries.nbt.CompoundTag;
import net.momirealms.craftengine.libraries.nbt.Tag;
import net.momirealms.craftengine.proxy.bukkit.craftbukkit.inventory.CraftInventoryProxy;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.HumanEntity;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.util.Collections;
import java.util.List;
import java.util.function.BiFunction;

public final class CuttingBoardBlockEntityController extends BlockEntityController implements BukkitContainer, WorldlyContainer, InventoryHolder {

    private static final String STORED_ITEM = "stored_item";
    private static final String ITEM_CARVED = "item_carved";
    private static final String DATA_VERSION = "data_version";
    private static final int[] SLOT = {0};

    private final FarmersDelightPlugin plugin;
    private final CuttingBoardBlockBehavior behavior;
    private final Object container;
    private final Inventory inventory;
    private Item item = Item.empty();
    private boolean itemCarved;
    private int maxStackSize = 99;
    private volatile CompoundTag pendingLoadData;
    private volatile boolean unreadable;
    // Snapshot taken when the plugin-side entity is dropped on chunk unload. CraftEngine's chunk cache can
    // serve this same controller object back on a quick reload without ever re-running loadCustomData, so
    // the snapshot both feeds saveCustomData while the entity is gone and re-hydrates the entity on reload.
    private volatile CompoundTag pendingSaveData;
    // Guards loadPendingDataIfReady against re-entry from entity-creation hooks that flush pending data.
    private volatile boolean applyingPendingLoad;

    public CuttingBoardBlockEntityController(FarmersDelightPlugin plugin, BlockEntity blockEntity, CuttingBoardBlockBehavior behavior) {
        super(blockEntity);
        this.plugin = plugin;
        this.behavior = behavior;
        this.container = CraftEngine.instance().platform().createContainer(this);
        this.inventory = CraftInventoryProxy.INSTANCE.newInstance(this.container);
    }

    public Object container() {
        return this.container;
    }

    @Override
    public void saveCustomData(CompoundTag tag) {
        // Never apply pending data or read a Bukkit block here: either can synchronously request the chunk
        // CraftEngine is currently serializing. A lookup in the already-loaded entity map is safe.
        CompoundTag data = this.pendingSaveData;
        if (data != null) {
            tag.put(this.behavior.customDataKey(), data);
            return;
        }
        data = this.pendingLoadData;
        if (data != null) {
            tag.put(this.behavior.customDataKey(), data);
            return;
        }
        try (PerformanceProbe.Sample ignored = PerformanceProbe.begin(PerformanceProbe.Operation.SERIALIZATION)) {
            World world = getBukkitWorld();
            if (world != null) {
                CuttingBoardBlockEntity entity = CuttingBoardBlockBehavior.getBlockEntity(world,
                        new BlockPosKey(this.blockEntity.pos));
                if (entity != null) {
                    refreshFromEntity(entity);
                }
            }
            data = buildSaveData();
            if (data == null) return;
            tag.put(this.behavior.customDataKey(), data);
        }
    }

    private CompoundTag buildSaveData() {
        if (this.item == null || this.item.isEmpty()) return null;

        CompoundTag data = new CompoundTag();
        data.putInt(DATA_VERSION, VersionHelper.WORLD_VERSION);
        Tag itemTag = ItemUtils.saveBukkitItemAsTag(CeItemInterop.asBukkitStack(this.item));
        if (itemTag != null) {
            data.put(STORED_ITEM, itemTag);
        }
        data.putBoolean(ITEM_CARVED, this.itemCarved);
        return data;
    }

    public void passivate(CuttingBoardBlockEntity entity) {
        if (entity == null) {
            return;
        }
        if (pendingLoadData != null) {
            // Keep the original payload parked. A new runtime entity may retry after a chunk reload.
            unreadable = false;
            return;
        }
        refreshFromEntity(entity);
        this.pendingSaveData = buildSaveData();
        CustomBlockUtils.markBlockEntityDirty(this.blockEntity);
    }

    @Override
    public void loadCustomData(CompoundTag tag) {
        CompoundTag data = tag.getCompound(this.behavior.customDataKey());
        if (data == null) return;
        queueLoadData(data);
    }

    @Override
    public void loadCustomDataFromItem(Item item) {
        CompoundTag data = CustomBlockUtils.getNestedComponentCompound(item, DataComponentKeys.BLOCK_ENTITY_DATA,
                this.behavior.customDataKey());
        if (data == null) return;
        queueLoadData(data);
    }

    public void loadPendingDataIfReady() {
        if (this.applyingPendingLoad || unreadable) {
            return;
        }
        if (this.pendingLoadData == null && this.pendingSaveData != null) {
            // Chunk reload served from CraftEngine's chunk cache: loadCustomData never ran (no
            // deserialization), so the passivation snapshot is the authoritative state to re-hydrate from.
            this.pendingLoadData = this.pendingSaveData;
            this.pendingSaveData = null;
        }
        CompoundTag data = this.pendingLoadData;
        if (data == null) {
            return;
        }
        this.applyingPendingLoad = true;
        try {
            if (loadData(data)) {
                this.pendingLoadData = null;
            }
        } finally {
            this.applyingPendingLoad = false;
        }
    }

    private void queueLoadData(CompoundTag data) {
        // Freshly deserialized/item-packed data is authoritative; discard any stale passivation snapshot.
        this.pendingSaveData = null;
        this.pendingLoadData = data;
        unreadable = false;
        loadPendingDataIfReady();
    }

    private boolean loadData(CompoundTag data) {
        World world = getBukkitWorld();
        if (world == null) return false;

        BlockPosKey posKey = new BlockPosKey(this.blockEntity.pos);
        CuttingBoardBlockEntity entity = CuttingBoardBlockBehavior.getBlockEntity(world, posKey);
        if (entity != null && entity.hasItem()) {
            // A live entity that already holds an item is newer than this parked snapshot, so consume the
            // snapshot instead of replacing newer state with stale data.
            return true;
        }
        if (data.get(STORED_ITEM) == null) {
            if (entity != null) entity.preserveInventory(null);
            return true;
        }
        boolean created = entity == null;
        if (created) {
            entity = new CuttingBoardBlockEntity(plugin, posKey, world);
        }
        ItemStack storedItem = decodeItem(entity, data, world, ItemUtils::parseStoredItem);
        if (storedItem == null) {
            unreadable = true;
            this.item = Item.empty();
            this.itemCarved = false;
            if (created) CuttingBoardBlockBehavior.putBlockEntity(world, posKey, entity);
            return false;
        }
        BlockFace facing = CustomBlockUtils.getFacing(posKey.toLocation(world).getBlock());
        boolean carved = data.getBoolean(ITEM_CARVED, false);
        // A live but empty entity must not shadow the parked snapshot: fill that entity instead of dropping
        // the stored item, which is what a write that created the entity before this load would otherwise do.
        entity.setItem(storedItem, world, posKey, facing, carved);
        if (created) {
            CuttingBoardBlockBehavior.putBlockEntity(world, posKey, entity);
        }
        refreshFromEntity(entity);
        return true;
    }

    static ItemStack decodeItem(CuttingBoardBlockEntity entity, CompoundTag data, World world,
                                BiFunction<Tag, Integer, ItemStack> decoder) {
        int version = data.getInt(DATA_VERSION, -1);
        try {
            ItemStack stack = StoredStationItem.requireStoredItem(data.get(STORED_ITEM), version, decoder);
            entity.preserveInventory(null);
            return stack;
        } catch (RuntimeException failure) {
            entity.preserveInventory(data);
            StoredStationItem.warnLockedInventory("cutting_board", world, entity.getPosKey(), version, failure);
            return null;
        }
    }

    private CuttingBoardBlockEntity getOrCreateEntity() {
        World world = getBukkitWorld();
        if (world == null) return null;

        BlockPosKey posKey = new BlockPosKey(this.blockEntity.pos);
        CuttingBoardBlockEntity entity = CuttingBoardBlockBehavior.getBlockEntity(world, posKey);
        if (entity == null) {
            // Apply parked saved data before creating a blank entity that would shadow it (deferred
            // startup load, or a chunk served from CraftEngine's chunk cache). Runs before the hopper
            // accept decision, so canPlaceItem sees the stored item instead of an empty board.
            loadPendingDataIfReady();
            entity = CuttingBoardBlockBehavior.getBlockEntity(world, posKey);
        }
        if (pendingLoadData != null || (entity != null && entity.isInventoryLocked())) return null;
        if (entity == null) {
            entity = new CuttingBoardBlockEntity(plugin, posKey, world);
            CuttingBoardBlockBehavior.putBlockEntity(world, posKey, entity);
        }
        return entity;
    }

    void refreshFromEntity(CuttingBoardBlockEntity entity) {
        this.item = CeItemInterop.normalize(BukkitItemManager.instance().wrap(entity.getStoredItem()));
        this.itemCarved = entity.isItemCarved();
    }

    public void setChangedFromEntity(CuttingBoardBlockEntity entity) {
        if (entity != null) {
            refreshFromEntity(entity);
        }
        CustomBlockUtils.markBlockEntityDirty(this.blockEntity);
    }

    private void writeToEntity() {
        World world = getBukkitWorld();
        if (world == null) return;

        BlockPosKey posKey = new BlockPosKey(this.blockEntity.pos);
        // Parked controller data has to reach the entity before this write decides anything: the container can
        // be mutated without ever passing through canPlaceItem, and a blank entity created here would shadow
        // the snapshot that a later apply discards, so the stored item would be lost. The helper creates the
        // entity when there is none; it also refreshes this shadow from the snapshot it applies.
        CuttingBoardBlockEntity entity = getOrCreateEntity();
        if (entity == null) return;

        ItemStack stack = CeItemInterop.asBukkitStack(this.item);
        if (stack == null || stack.getType().isAir()) {
            entity.clearItem();
            this.itemCarved = false;
        } else {
            entity.setStoredItem(stack, world, posKey, CustomBlockUtils.getFacing(posKey.toLocation(world).getBlock()), this.itemCarved);
        }

        CustomBlockUtils.markBlockEntityDirty(this.blockEntity);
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
        return 1;
    }

    @Override
    public boolean isEmpty() {
        return this.item == null || this.item.isEmpty();
    }

    @Override
    public Item getItem(int slot) {
        if (isInvalidSlot(slot)) return Item.empty();
        return this.item;
    }

    @Override
    public Item removeItem(int slot, int count) {
        if (isInvalidSlot(slot) || count <= 0) {
            return Item.empty();
        }
        Item item = getItem(slot);
        if (item == null || item.isEmpty()) {
            return Item.empty();
        }

        Item result;
        if (item.count() <= count) {
            result = item;
            this.item = Item.empty();
            this.itemCarved = false;
        } else {
            result = item.copyWithCount(count);
            item.shrink(count);
        }
        setChanged();
        return result;
    }

    @Override
    public Item removeItemNoUpdate(int slot) {
        if (isInvalidSlot(slot)) {
            return Item.empty();
        }
        Item item = getItem(slot);
        if (item == null || item.isEmpty()) {
            return Item.empty();
        }
        this.item = Item.empty();
        this.itemCarved = false;
        setChanged();
        return item;
    }

    @Override
    public void setItem(int slot, Item item) {
        if (isInvalidSlot(slot)) return;
        this.item = CeItemInterop.normalize(item);
        if (this.item.isEmpty()) {
            this.itemCarved = false;
        }
        if (!this.item.isEmpty()) {
            int cappedStackSize = Math.min(this.maxStackSize, this.item.maxStackSize());
            if (this.item.count() > cappedStackSize) {
                this.item.count(cappedStackSize);
            }
        }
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
        return Collections.singletonList(this.item);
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
        if (pendingLoadData != null) return;
        this.item = Item.empty();
        this.itemCarved = false;
        setChanged();
    }

    @Override
    public boolean canPlaceItem(int slot, Item item) {
        if (slot != 0) {
            return false;
        }
        CuttingBoardBlockEntity entity = getOrCreateEntity();
        if (entity == null) return false;
        if (!entity.hasItem()) return true;
        // Once the board holds an item, allow more only when stacking is enabled,
        // the items match, and the amount is below the stack limit.
        ItemStack stored = entity.getStoredItem();
        ItemStack incoming = CeItemInterop.asBukkitStack(item);
        return plugin != null
                && plugin.isCuttingBoardStackingEnabled()
                && stored != null
                && incoming != null
                && stored.isSimilar(incoming)
                && stored.getAmount() < stackLimit(stored);
    }

    private int stackLimit(ItemStack stored) {
        return Math.max(1, Math.min(this.behavior.getMaxStackAmount(),
                Math.min(this.maxStackSize, stored.getMaxStackSize())));
    }

    // CE 26.12 narrows the destination from Object to Container. Both descriptors must enforce the same policy.
    public boolean canTakeItem(Container into, int slot, Item item) {
        return canTakeItem((Object) into, slot, item);
    }

    public boolean canTakeItem(Object into, int slot, Item item) {
        return !isInvalidSlot(slot);
    }

    @Override
    public int[] getSlotsForFace(Direction direction) {
        return SLOT;
    }

    @Override
    public boolean canPlaceItemThroughFace(int slot, Item stack, Direction direction) {
        return direction != Direction.DOWN && canPlaceItem(slot, stack);
    }

    @Override
    public boolean canTakeItemThroughFace(int slot, Item stack, Direction direction) {
        return direction == Direction.DOWN && !isInvalidSlot(slot);
    }

    private boolean isInvalidSlot(int slot) {
        return slot != 0 || pendingLoadData != null;
    }

    private World getBukkitWorld() {
        return CustomBlockUtils.getBukkitWorld(this.blockEntity);
    }
}
