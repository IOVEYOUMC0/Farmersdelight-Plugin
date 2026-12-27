package com.huidu.farmersdelight.block.behavior;

import com.huidu.farmersdelight.api.util.ItemDelivery;
import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.config.HeatSourceConfig;
import com.huidu.farmersdelight.gui.CookingPotGui;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.manager.HandleManager;
import com.huidu.farmersdelight.manager.TickManager;
import com.huidu.farmersdelight.manager.TrayManager;
import com.huidu.farmersdelight.recipe.PotIngredientFillPlan;
import com.huidu.farmersdelight.statistics.GameplayCounters;
import com.huidu.farmersdelight.util.BehaviorArgParser;
import com.huidu.farmersdelight.util.BlockPosKey;
import com.huidu.farmersdelight.util.Constants;
import com.huidu.farmersdelight.util.compat.CraftEngineAdapter;
import com.huidu.farmersdelight.util.compat.KaleidoscopeCompat;
import com.huidu.farmersdelight.util.compat.KaleidoscopePotFill;
import com.huidu.farmersdelight.util.CustomBlockUtils;
import com.huidu.farmersdelight.util.ItemUtils;
import com.huidu.farmersdelight.util.ManagerSupport;
import com.huidu.farmersdelight.util.PermissionChecker;
import com.huidu.farmersdelight.util.compat.ProtectionChecks;
import com.huidu.farmersdelight.visual.ItemDisplayManager;
import net.momirealms.craftengine.bukkit.api.CraftEngineBlocks;
import net.kyori.adventure.text.Component;
import net.momirealms.craftengine.core.block.BlockDefinition;
import net.momirealms.craftengine.core.block.ImmutableBlockState;
import net.momirealms.craftengine.core.block.behavior.BlockBehaviorFactory;
import net.momirealms.craftengine.core.block.behavior.EntityBlock;
import net.momirealms.craftengine.core.block.behavior.WorldlyContainerHolder;
import net.momirealms.craftengine.core.block.entity.BlockEntity;
import net.momirealms.craftengine.core.block.entity.BlockEntityController;
import net.momirealms.craftengine.core.block.property.Property;
import net.momirealms.craftengine.core.plugin.config.ConfigSection;
import net.momirealms.craftengine.core.entity.player.InteractionHand;
import net.momirealms.craftengine.core.entity.player.InteractionResult;
import net.momirealms.craftengine.core.util.Direction;
import net.momirealms.craftengine.core.world.BlockPos;
import net.momirealms.craftengine.core.world.CEWorld;
import net.momirealms.craftengine.core.world.context.UseOnContext;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

public class CookingPotBlockBehavior extends FarmersDelightBlockBehavior implements EntityBlock, WorldlyContainerHolder {

    @Override
    public boolean isPathFindable(Object thisBlock, Object[] args) {
        return false;
    }

    public static final int INVENTORY_SIZE = 9;
    public static final String SUPPORT_PROPERTY = "support";

    private static final Map<UUID, Map<BlockPosKey, CookingPotBlockEntity>> worldBlockEntities = new ConcurrentHashMap<>();
    // Per-chunk index of block entity positions in the authoritative map: worldId -> (chunkKey -> set of posKeys).
    // Must be maintained in lockstep with structural writes to worldBlockEntities, otherwise on chunk unload
    // missed entities won't be saved, losing pot contents.
    private static final Map<UUID, Map<Long, Set<BlockPosKey>>> chunkIndex = new ConcurrentHashMap<>();
    // Progress text uses ProxyItemDisplayManager (packet-only TextDisplay) — value is the
    // proxy entityId. The proxy manager handles chunk-tracked viewer selection, distance filter, and
    // text diff internally, so per-pot visibility / throttle caches are gone.
    private static final Map<UUID, Map<BlockPosKey, Integer>> worldProgressDisplays = new ConcurrentHashMap<>();
    // Resolved recipe display name per pot, computed once when the recipe item is set (getDisplayName runs a
    // getItemMeta clone + translation chain) so the progress-display tick doesn't re-derive an unchanging
    // name every interval. Per-world-keyed (via DisplayStateKey) so two pots at the same x,y,z in different
    // worlds don't share state; the text is viewer-independent, so one cached string serves all viewers.
    private static final Map<DisplayStateKey, String> cookingRecipeNames = new ConcurrentHashMap<>();

    private record DisplayStateKey(UUID worldId, BlockPosKey pos) {
    }

    private static DisplayStateKey stateKey(World world, BlockPosKey posKey) {
        return new DisplayStateKey(world.getUID(), posKey);
    }

    private record Config(
            String permission,
            boolean openWhileSneaking,
            boolean placeTrayOnOpen,
            boolean supportDisplayEnabled,
            boolean requireNonFullSupport,
            String boilSound,
            String soupBoilSound,
            Double soundChance,
            Double soundVolume,
            Double soundPitchMin,
            Double soundPitchMax,
            String customDataKey,
            CookingPotLayout layout,
            String customRecipeGroupId,
            String titleOverride,
            String handleToggleSound,
            float handleToggleSoundVolume,
            float handleToggleSoundPitch,
            Property<String> supportProperty
    ) {}

    private final FarmersDelightPlugin plugin;
    private final Config config;
    private int controllerId;

    private CookingPotBlockBehavior(FarmersDelightPlugin plugin, BlockDefinition block, Config config) {
        super(block);
        this.plugin = plugin;
        this.config = config;
    }

    @Override
    public BlockEntityController createBlockEntityController(BlockEntity blockEntity) {
        return new CookingPotBlockEntityController(plugin, blockEntity, this);
    }

    @Override
    public void initControllerId(int id) {
        this.controllerId = id;
    }

    @Override
    public boolean hasAnalogOutputSignal(Object thisBlock, Object[] args) {
        return true;
    }

    @Override
    public int getAnalogOutputSignal(Object thisBlock, Object[] args) {
        // args[1] = Level, args[2] = BlockPos. Comparator strength measures all inventory slots.
        // Average each slot's amount / min(slotLimit, maxStackSize), then give any non-empty pot a floor of 1.
        World world = CraftEngineAdapter.toWorld(args[1]);
        BlockPos pos = CraftEngineAdapter.toBlockPos(args[2]);
        if (world == null || pos == null) {
            return 0;
        }
        CookingPotBlockEntity entity = getBlockEntity(world, pos);
        if (entity == null) {
            return 0;
        }
        return entity.getComparatorOutput();
    }

    public static CookingPotBlockEntity getBlockEntity(World world, BlockPos pos) {
        return getBlockEntity(world, new BlockPosKey(pos));
    }

    public static CookingPotBlockEntity getBlockEntity(World world, BlockPosKey posKey) {
        if (world == null || posKey == null) return null;
        Map<BlockPosKey, CookingPotBlockEntity> worldEntities = worldBlockEntities.get(world.getUID());
        if (worldEntities == null) return null;
        CookingPotBlockEntity entity = worldEntities.get(posKey);
        if (entity != null) {
            entity.setWorld(world);
        }
        return entity;
    }

    public static CookingPotBlockEntity getBlockEntity(Location location) {
        if (location == null || location.getWorld() == null) return null;
        return getBlockEntity(location.getWorld(), new BlockPosKey(location));
    }

    public static CookingPotBlockEntity getOrCreateBlockEntity(Location location) {
        if (location == null || location.getWorld() == null) {
            return null;
        }
        World world = location.getWorld();
        BlockPosKey posKey = new BlockPosKey(location);
        return getOrCreateBlockEntity(world, posKey, getBlockBehavior(location));
    }

    // Behaviour is resolved once by the caller so the guard and the create share a single block-state lookup.
    private static CookingPotBlockEntity getOrCreateBlockEntity(World world, BlockPosKey posKey, CookingPotBlockBehavior behavior) {
        Map<BlockPosKey, CookingPotBlockEntity> worldEntities = worldBlockEntities.computeIfAbsent(
                world.getUID(), k -> new ConcurrentHashMap<>());
        // Maintain the index only when a new entity is actually created: the mapping function running means a structural write happened.
        boolean[] created = {false};
        CookingPotBlockEntity entity = worldEntities.computeIfAbsent(posKey, key -> {
            created[0] = true;
            return createBlockEntity(key, world, behavior);
        });
        if (created[0]) {
            indexAdd(world.getUID(), posKey);
            // A brand-new entity may shadow saved state the controller has not applied yet (startup's
            // throttled chunk scan, or a chunk served from CraftEngine's chunk cache where loadCustomData
            // never re-ran). Flush it now so the first interaction sees the stored contents instead of a
            // blank pot whose later save would wipe them. Re-entry from loadData's own getOrCreate call is
            // blocked by the controller's applyingPendingLoad guard.
            CustomBlockUtils.notifyControllerChanged(world, posKey, CookingPotBlockEntityController.class,
                    behavior == null ? null : behavior.controllerId,
                    CookingPotBlockEntityController::loadPendingDataIfReady);
        }
        if (behavior != null) {
            entity.applyBehavior(behavior);
        }
        entity.setWorld(world);
        return entity;
    }

    private static CookingPotBlockEntity createBlockEntity(BlockPosKey key, World world, CookingPotBlockBehavior behavior) {
        CookingPotLayout layout = behavior != null ? behavior.getLayout() : CookingPotLayout.DEFAULT;
        String recipeGroup = behavior != null ? behavior.getCustomRecipeGroupId() : null;
        // The behavior carries the plugin; the no-behavior path (a tracked pot whose block state was not
        // resolved) is the only one that has to look it up.
        FarmersDelightPlugin owner = behavior != null ? behavior.plugin : FarmersDelightPlugin.getInstance();
        return new CookingPotBlockEntity(owner, key, world, layout, recipeGroup);
    }

    public static CookingPotBlockBehavior getBlockBehavior(Location location) {
        if (location == null || location.getWorld() == null) return null;
        Block block = location.getBlock();
        ImmutableBlockState state = CraftEngineBlocks.getCustomBlockState(block);
        if (state == null) return null;
        return CustomBlockUtils.getBehavior(state, CookingPotBlockBehavior.class);
    }

    public static Map<BlockPosKey, CookingPotBlockEntity> getAllBlockEntities(World world) {
        if (world == null) return Map.of();
        Map<BlockPosKey, CookingPotBlockEntity> worldEntities = worldBlockEntities.get(world.getUID());
        if (worldEntities != null && !worldEntities.isEmpty()) {
            return worldEntities;
        }
        return Map.of();
    }

    /** Tracked pot count without materialising the per-world map; used for the bounded cleanup sweep. */
    public static int getBlockEntityCount(World world) {
        return world == null ? 0 : getBlockEntityCountByWorld(world.getUID());
    }

    public static int getBlockEntityCountByWorld(UUID worldId) {
        Map<BlockPosKey, CookingPotBlockEntity> worldEntities = worldBlockEntities.get(worldId);
        return worldEntities == null ? 0 : worldEntities.size();
    }

    public static Set<Map.Entry<BlockPosKey, CookingPotBlockEntity>> getBlockEntityEntries(World world) {
        if (world == null) return Set.of();
        Map<BlockPosKey, CookingPotBlockEntity> worldEntities = worldBlockEntities.get(world.getUID());
        if (worldEntities != null && !worldEntities.isEmpty()) {
            return worldEntities.entrySet();
        }
        return Set.of();
    }

    private static void indexAdd(UUID worldId, BlockPosKey posKey) {
        chunkIndex.computeIfAbsent(worldId, k -> new ConcurrentHashMap<>())
                .computeIfAbsent(ManagerSupport.chunkKey(posKey.x() >> 4, posKey.z() >> 4), k -> ConcurrentHashMap.newKeySet())
                .add(posKey);
    }

    private static void indexRemove(UUID worldId, BlockPosKey posKey) {
        Map<Long, Set<BlockPosKey>> worldChunks = chunkIndex.get(worldId);
        if (worldChunks == null) return;
        long ck = ManagerSupport.chunkKey(posKey.x() >> 4, posKey.z() >> 4);
        Set<BlockPosKey> set = worldChunks.get(ck);
        if (set == null) return;
        set.remove(posKey);
        if (set.isEmpty()) worldChunks.remove(ck);
        if (worldChunks.isEmpty()) chunkIndex.remove(worldId);
    }

    public static Map<BlockPosKey, CookingPotBlockEntity> getBlockEntitiesInChunk(World world, int chunkX, int chunkZ) {
        Map<BlockPosKey, CookingPotBlockEntity> result = new HashMap<>();
        if (world == null) return result;
        Map<Long, Set<BlockPosKey>> worldChunks = chunkIndex.get(world.getUID());
        if (worldChunks == null) return result;
        Set<BlockPosKey> posKeys = worldChunks.get(ManagerSupport.chunkKey(chunkX, chunkZ));
        if (posKeys == null) return result;
        Map<BlockPosKey, CookingPotBlockEntity> worldEntities = worldBlockEntities.get(world.getUID());
        if (worldEntities == null) return result;
        for (BlockPosKey posKey : posKeys) {
            CookingPotBlockEntity entity = worldEntities.get(posKey);
            if (entity != null) result.put(posKey, entity);
        }
        return result;
    }

    public static List<Location> getBlockEntityLocations() {
        List<Location> locations = new ArrayList<>();
        for (Map<BlockPosKey, CookingPotBlockEntity> worldEntities : worldBlockEntities.values()) {
            for (Map.Entry<BlockPosKey, CookingPotBlockEntity> entry : worldEntities.entrySet()) {
                World world = entry.getValue().getWorld();
                if (world != null) {
                    locations.add(entry.getKey().toLocation(world));
                }
            }
        }
        return locations;
    }

    public static boolean hasAnyBlockEntities() {
        for (Map<BlockPosKey, CookingPotBlockEntity> worldEntities : worldBlockEntities.values()) {
            if (!worldEntities.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    public String getBoilSound() {
        return config.boilSound();
    }

    public String getSoupBoilSound() {
        return config.soupBoilSound();
    }

    public Double getSoundChance() {
        return config.soundChance();
    }

    public Double getSoundVolume() {
        return config.soundVolume();
    }

    public Double getSoundPitchMin() {
        return config.soundPitchMin();
    }

    public Double getSoundPitchMax() {
        return config.soundPitchMax();
    }

    public String getCustomDataKey() {
        return config.customDataKey();
    }

    public Property<String> getSupportProperty() {
        return config.supportProperty();
    }

    public boolean isSupportDisplayEnabled() {
        return config.supportDisplayEnabled();
    }

    public boolean requiresNonFullSupport() {
        return config.requireNonFullSupport();
    }

    public String getHandleToggleSound() {
        return config.handleToggleSound();
    }

    public float getHandleToggleSoundVolume() {
        return config.handleToggleSoundVolume();
    }

    public float getHandleToggleSoundPitch() {
        return config.handleToggleSoundPitch();
    }

    public CookingPotLayout getLayout() {
        return config.layout();
    }

    public String getCustomRecipeGroupId() {
        return config.customRecipeGroupId();
    }

    public String getTitleOverride() {
        return config.titleOverride();
    }

    public static void removeBlockEntity(World world, BlockPos pos) {
        removeBlockEntity(world, new BlockPosKey(pos));
    }

    public static void removeBlockEntity(World world, BlockPosKey posKey) {
        removeBlockEntity(world, posKey, true);
    }

    public static void removeBlockEntity(World world, BlockPosKey posKey, boolean removeStoredData) {
        if (world == null || posKey == null) return;
        FarmersDelightPlugin plugin = FarmersDelightPlugin.getInstance();
        if (plugin != null && plugin.getTickManager() != null) {
            plugin.getTickManager().markInactive(world, posKey, TickManager.BlockType.COOKING_POT);
        }
        removeProgressDisplay(world, posKey);
        Map<BlockPosKey, CookingPotBlockEntity> worldEntities = worldBlockEntities.get(world.getUID());
        if (worldEntities != null) {
            // Remove from the index only when actually removed from the authoritative map, keeping the two in sync.
            if (worldEntities.remove(posKey) != null) {
                indexRemove(world.getUID(), posKey);
            }
        }

        TrayManager trayManager = null;
        if (plugin != null) {
            trayManager = plugin.getTrayManager();
        }
        if (trayManager != null) {
            trayManager.removeTrayIfAutoPlaced(world, posKey.toBlockPos());
        }

        if (removeStoredData) {
            CustomBlockUtils.removeCraftEngineBlockEntity(world, posKey);
        }
    }

    public static void cleanupWorld(UUID worldId) {
        cleanupWorld(worldId, true);
    }

    public static void cleanupWorld(UUID worldId, boolean removeDisplayEntities) {
        Map<BlockPosKey, CookingPotBlockEntity> worldEntities = worldBlockEntities.remove(worldId);
        if (worldEntities != null) {
            worldEntities.clear();
        }
        // On whole-world removal, also discard that world's chunk index.
        chunkIndex.remove(worldId);
        Map<BlockPosKey, Integer> displays = worldProgressDisplays.remove(worldId);
        if (displays != null) {
            FarmersDelightPlugin plugin = FarmersDelightPlugin.getInstance();
            ItemDisplayManager visualManager = plugin == null ? null : plugin.getItemDisplayManager();
            for (Map.Entry<BlockPosKey, Integer> entry : displays.entrySet()) {
                if (removeDisplayEntities && visualManager != null) {
                    visualManager.destroyDisplay(entry.getValue());
                }
                cookingRecipeNames.remove(new DisplayStateKey(worldId, entry.getKey()));
            }
            displays.clear();
        }
    }

    public static void cleanupAll() {
        cleanupAll(true);
    }

    public static void cleanupAll(boolean removeDisplayEntities) {
        for (Map<BlockPosKey, CookingPotBlockEntity> worldEntities : worldBlockEntities.values()) {
            worldEntities.clear();
        }
        worldBlockEntities.clear();
        // When clearing the authoritative map, also clear the chunk index.
        chunkIndex.clear();
        FarmersDelightPlugin plugin = FarmersDelightPlugin.getInstance();
        ItemDisplayManager visualManager = plugin == null ? null : plugin.getItemDisplayManager();
        for (Map<BlockPosKey, Integer> displays : worldProgressDisplays.values()) {
            if (removeDisplayEntities && visualManager != null) {
                for (Integer entityId : displays.values()) {
                    visualManager.destroyDisplay(entityId);
                }
            }
            displays.clear();
        }
        worldProgressDisplays.clear();
        cookingRecipeNames.clear();
    }

    public static void collectLiveDisplayIds(Set<Integer> out) {
        for (Map<BlockPosKey, Integer> displays : worldProgressDisplays.values()) {
            out.addAll(displays.values());
        }
    }

    /** Whether the held item is the pot block item, i.e. the click means "place a pot" rather than "open this one". */
    private static boolean placesCookingPot(ItemStack heldItem) {
        return heldItem != null && !heldItem.getType().isAir()
                && Constants.BLOCK_COOKING_POT.equals(ItemUtils.getCustomItemId(heldItem));
    }

    public static void updateProgressDisplay(World world, BlockPosKey posKey, int progressPercent) {
        FarmersDelightPlugin plugin = FarmersDelightPlugin.getInstance();
        if (world == null || posKey == null || progressPercent <= 0
                || (plugin == null || !plugin.isCookingPotProgressDisplayEnabled())) {
            removeProgressDisplay(world, posKey);
            return;
        }

        DisplayStateKey stateKey = stateKey(world, posKey);
        String text;
        if (plugin.isShowRecipeNameInProgressDisplay()) {
            String recipeName = cookingRecipeNames.get(stateKey);
            if (recipeName != null) {
                text = recipeName + " " + progressPercent + "%";
            } else {
                text = progressPercent + "%";
            }
        } else {
            text = progressPercent + "%";
        }

        ItemDisplayManager visualManager = plugin.getItemDisplayManager();
        if (visualManager == null || !visualManager.isAvailable()) {
            return;
        }

        Component component = Component.text(text);
        Map<BlockPosKey, Integer> worldDisplays = worldProgressDisplays.computeIfAbsent(
                world.getUID(), ignored -> new ConcurrentHashMap<>());
        Integer existingId = worldDisplays.get(posKey);
        if (existingId != null) {
            // updateText returns false only when the proxy id is gone (e.g. cleanup raced); re-spawn.
            if (visualManager.updateText(existingId, component)) {
                return;
            }
            worldDisplays.remove(posKey);
        }

        double yOffset = plugin.getCookingPotProgressDisplayYOffset();
        float scale = plugin.getCookingPotProgressDisplayScale();
        Location displayLoc = posKey.toLocation(world).clone().add(0.5, yOffset, 0.5);
        Transformation transformation = new Transformation(
                new Vector3f(0f, 0f, 0f),
                new AxisAngle4f(0f, 0f, 0f, 1f),
                new Vector3f(scale, scale, scale),
                new AxisAngle4f(0f, 0f, 0f, 1f));
        int newId = visualManager.createTextDisplay(new ItemDisplayManager.TextDisplaySpec(
                displayLoc,
                component,
                transformation,
                Color.fromARGB(0, 0, 0, 0),
                true,
                false));
        if (newId >= 0) {
            worldDisplays.put(posKey, newId);
        }
    }

    public static void setCookingRecipeItem(World world, BlockPosKey posKey, ItemStack recipeItem) {
        if (world == null || posKey == null) {
            return;
        }
        DisplayStateKey stateKey = stateKey(world, posKey);
        if (recipeItem != null && !recipeItem.getType().isAir()) {
            // Resolve the display name once here — it doesn't change while this recipe cooks, so the
            // progress-display tick just reads it back instead of re-deriving it every interval.
            cookingRecipeNames.put(stateKey, ItemUtils.getDisplayName(recipeItem));
        } else {
            cookingRecipeNames.remove(stateKey);
        }
    }

    public static void removeProgressDisplay(World world, BlockPosKey posKey) {
        if (world == null || posKey == null) return;

        Map<BlockPosKey, Integer> displays = worldProgressDisplays.get(world.getUID());
        if (displays != null) {
            Integer entityId = displays.remove(posKey);
            FarmersDelightPlugin plugin = FarmersDelightPlugin.getInstance();
            ItemDisplayManager visualManager = plugin == null ? null : plugin.getItemDisplayManager();
            if (entityId != null && visualManager != null) {
                visualManager.destroyDisplay(entityId);
            }
        }
        cookingRecipeNames.remove(stateKey(world, posKey));
    }

    public static void saveAllData() {
        for (Map.Entry<UUID, Map<BlockPosKey, CookingPotBlockEntity>> worldEntry : worldBlockEntities.entrySet()) {
            World world = Bukkit.getWorld(worldEntry.getKey());
            if (world == null) continue;

            for (Map.Entry<BlockPosKey, CookingPotBlockEntity> posEntry : worldEntry.getValue().entrySet()) {
                BlockPosKey posKey = posEntry.getKey();
                try {
                    saveBlockEntityData(world, posKey);
                } catch (RuntimeException | LinkageError failure) {
                    // One broken pot must not abort the rest of the shutdown batch.
                    org.bukkit.Bukkit.getLogger().log(java.util.logging.Level.WARNING,
                            "Failed to save FarmersDelight cooking pot at " + posKey, failure);
                }
            }
        }
    }

    public static void markAllBlockEntitiesDirty() {
        for (Map.Entry<UUID, Map<BlockPosKey, CookingPotBlockEntity>> worldEntry : worldBlockEntities.entrySet()) {
            World world = Bukkit.getWorld(worldEntry.getKey());
            if (world == null) continue;

            for (BlockPosKey posKey : worldEntry.getValue().keySet()) {
                try {
                    markBlockEntityDirty(world, posKey);
                } catch (RuntimeException | LinkageError failure) {
                    org.bukkit.Bukkit.getLogger().log(java.util.logging.Level.WARNING,
                            "Failed to mark FarmersDelight cooking pot dirty at " + posKey, failure);
                }
            }
        }
    }

    public static void saveBlockEntityData(World world, BlockPos pos) {
        saveBlockEntityData(world, new BlockPosKey(pos));
    }

    public static void saveBlockEntityData(World world, BlockPosKey posKey) {
        if (world == null || posKey == null) return;
        if (!hasCookingPotBehavior(world, posKey)) {
            // The CE state can be transiently unresolvable (a /ce reload unbinds states for the parse
            // window); deleting the stored NBT here would destroy a live pot's contents. Just mark the
            // chunk dirty — a genuinely replaced block is cleaned up by the break/removal callbacks.
            markBlockEntityDirty(world, posKey);
            return;
        }

        CookingPotBlockEntity entity = getBlockEntity(world, posKey);
        if (notifyControllerChanged(world, posKey, entity)) {
            return;
        }

        markBlockEntityDirty(world, posKey);
    }

    public static void passivateBlockEntityData(World world, BlockPosKey posKey) {
        if (world == null || posKey == null) return;
        CookingPotBlockEntity entity = getBlockEntity(world, posKey);
        if (entity == null) {
            saveBlockEntityData(world, posKey);
            return;
        }
        CookingPotBlockBehavior behavior = getBlockBehavior(posKey.toLocation(world));
        Integer controllerId = behavior == null ? null : behavior.controllerId;
        boolean stashed = CustomBlockUtils.notifyControllerChanged(world, posKey,
                CookingPotBlockEntityController.class, controllerId,
                controller -> controller.passivate(entity));
        if (!stashed) {
            saveBlockEntityData(world, posKey);
        }
    }

    public static void flushPendingControllerData(World world, BlockPosKey posKey) {
        if (world == null || posKey == null) return;
        CookingPotBlockBehavior behavior = getBlockBehavior(posKey.toLocation(world));
        Integer controllerId = behavior == null ? null : behavior.controllerId;
        CustomBlockUtils.notifyControllerChanged(world, posKey, CookingPotBlockEntityController.class,
                controllerId, CookingPotBlockEntityController::loadPendingDataIfReady);
    }

    private static boolean notifyControllerChanged(World world, BlockPosKey posKey, CookingPotBlockEntity entity) {
        CookingPotBlockBehavior behavior = world != null && posKey != null ? getBlockBehavior(posKey.toLocation(world)) : null;
        Integer controllerId = behavior == null ? null : behavior.controllerId;
        return CustomBlockUtils.notifyControllerChanged(world, posKey, CookingPotBlockEntityController.class, controllerId,
                controller -> controller.setChangedFromEntity(entity));
    }

    public static void markBlockEntityDirty(World world, BlockPosKey posKey) {
        CustomBlockUtils.markBlockEntityDirty(world, posKey);
    }

    public static void loadBlockEntity(World world, BlockPos pos) {
        loadBlockEntity(world, new BlockPosKey(pos));
    }

    public static void loadBlockEntity(World world, BlockPosKey posKey) {
        if (posKey == null || !hasCookingPotBehavior(world, posKey)) return;
        getOrCreateBlockEntity(posKey.toLocation(world));
    }

    public static boolean isCookingPotBlock(World world, BlockPosKey posKey) {
        return hasCookingPotBehavior(world, posKey);
    }

    public static boolean hasCookingPotBehavior(World world, BlockPosKey posKey) {
        if (world == null || posKey == null) {
            return false;
        }
        Block block = world.getBlockAt(posKey.x(), posKey.y(), posKey.z());
        return CustomBlockUtils.hasBehavior(block, CookingPotBlockBehavior.class);
    }

    public boolean commitRecipeFill(CookingPotBlockEntity entity, long version, ItemStack[] pot,
                                    PlayerInventory inventory, ItemStack[] before, ItemStack[] after) {
        World world = entity.getWorld();
        BlockPosKey key = entity.getPosKey();
        if (world == null || getBlockEntity(world, key) != entity || getBlockBehavior(key.toLocation(world)) != this
                || before.length != inventory.getStorageContents().length) return false;
        CookingPotBlockEntityController[] loaded = new CookingPotBlockEntityController[1];
        if (!CustomBlockUtils.notifyControllerChanged(world, key, CookingPotBlockEntityController.class,
                controllerId, controller -> loaded[0] = controller)) return false;
        synchronized (entity.getLock()) {
            if (entity.getInventoryVersion() != version || entity.hasOutputReservation()
                    || !loaded[0].acceptsRecipeFill(entity, pot)) return false;
            return CookingPotTransfer.commit(entity, version, pot, before, after, inventory.getMaxStackSize(),
                    inventory::getItem, inventory::setItem);
        }
    }

    // Recipe filling distributes single-item inserts to the least-filled compatible input slot.
    public static ItemStack insertIngredientSpreadLikeHopper(Location location, ItemStack item) {
        return insertThroughFace(location, item, Direction.UP, true);
    }

    public static ItemStack insertContainerLikeHopper(Location location, ItemStack item) {
        return insertThroughFace(location, item, Direction.NORTH, false);
    }

    private static ItemStack insertThroughFace(Location location, ItemStack item, Direction direction,
                                               boolean preferEmptySlots) {
        if (location == null || location.getWorld() == null || item == null || item.getType().isAir()) {
            return ItemUtils.cloneOrNull(item);
        }

        World world = location.getWorld();
        BlockPosKey posKey = new BlockPosKey(location);
        CEWorld ceWorld = CustomBlockUtils.getCEWorld(world);
        if (ceWorld == null) {
            return item.clone();
        }

        BlockEntity blockEntity = ceWorld.getBlockEntityAtIfLoaded(posKey.toBlockPos());
        if (blockEntity == null) {
            return item.clone();
        }

        // Resolve the behaviour once and reuse it (via the private overload) instead of probing the
        // block state again inside getOrCreateBlockEntity.
        CookingPotBlockBehavior behavior = getBlockBehavior(location);
        if (behavior == null) {
            return item.clone();
        }

        CookingPotBlockEntity entity = getOrCreateBlockEntity(world, posKey, behavior);
        if (entity == null) {
            return item.clone();
        }

        AtomicBoolean handled = new AtomicBoolean(false);
        ItemStack[] fallbackResult = new ItemStack[1];
        ItemStack result = blockEntity.controller.let(CookingPotBlockEntityController.class, behavior.controllerId, controller -> {
            handled.set(true);
            return insertThroughController(controller, entity, item, direction, preferEmptySlots);
        });
        if (!handled.get()) {
            blockEntity.controller.let(CookingPotBlockEntityController.class, controller -> {
                handled.set(true);
                fallbackResult[0] = insertThroughController(controller, entity, item, direction, preferEmptySlots);
            });
            result = fallbackResult[0];
        }
        if (!handled.get()) {
            return item.clone();
        }
        return result == null ? null : result.clone();
    }

    private static ItemStack insertThroughController(CookingPotBlockEntityController controller,
                                                     CookingPotBlockEntity entity,
                                                     ItemStack item,
                                                     Direction direction,
                                                     boolean preferEmptySlots) {
        synchronized (entity.getLock()) {
            if (entity.hasOutputReservation() || !controller.acceptsLayout(entity.getLayout())) return item.clone();
            controller.refreshFromEntity(entity);
            return controller.insertStackThroughFace(item, direction, preferEmptySlots);
        }
    }

    public static final BlockBehaviorFactory<CookingPotBlockBehavior> FACTORY = (BlockDefinition block, ConfigSection section) -> {
        Map<String, Object> arguments = section != null ? section.values() : Map.of();
        String permission = BehaviorArgParser.getString(arguments, "permission", "farmersdelight.use.cooking_pot");
        boolean openWhileSneaking = BehaviorArgParser.getBoolean(arguments, "open-while-sneaking", false);
        boolean placeTrayOnOpen = BehaviorArgParser.getBoolean(arguments, "place-tray-on-open", true);
        boolean supportDisplayEnabled = BehaviorArgParser.getBoolean(arguments, "support.display", "display-support", true);
        boolean requireNonFullSupport = BehaviorArgParser.getBoolean(arguments, "support.require-non-full", "require-non-full-support", true);
        // Grouped options read either nested ("sound: {chance, volume, ...}") or as the legacy flat keys
        // ("sound-chance", ...); see BehaviorArgParser. Two of them do not follow the path spelling: the soup boil
        // sound was "soup-boil-sound", and the handle sound was written under the section name itself.
        String boilSound = getNullableString(arguments, "boil.sound");
        String soupBoilSound = getNullableString(arguments, "boil.soup-sound", "soup-boil-sound");
        Double soundChance = getNullableDouble(arguments, "sound.chance");
        Double soundVolume = getNullableDouble(arguments, "sound.volume");
        Double soundPitchMin = getNullableDouble(arguments, "sound.pitch-min");
        Double soundPitchMax = getNullableDouble(arguments, "sound.pitch-max");
        String customDataKey = BehaviorArgParser.getString(arguments, "data-key", "farmersdelight:cooking_pot");
        String handleToggleSound = handleToggleSoundArgument(arguments);
        float handleToggleSoundVolume = Math.max(0.0F,
                BehaviorArgParser.getFloat(arguments, "handle-toggle-sound.volume", 0.7F));
        float handleToggleSoundPitch = Math.max(0.0F,
                BehaviorArgParser.getFloat(arguments, "handle-toggle-sound.pitch", 1.0F));
        Map<String, Object> custom = getMap(arguments);
        CookingPotLayout layout = CookingPotLayout.DEFAULT;
        String customRecipeGroupId = null;
        String titleOverride = null;
        if (custom != null && !custom.isEmpty()) {
            int inputSlots = BehaviorArgParser.getInt(custom, "input-slots", CookingPotLayout.DEFAULT.inputSlots().length);
            int pendingOutputSlots = BehaviorArgParser.getInt(custom, "pending-output-slots", CookingPotLayout.DEFAULT.pendingOutputSlots().length);
            int outputSlots = BehaviorArgParser.getInt(custom, "output-slots", CookingPotLayout.DEFAULT.outputSlots().length);
            int containerSlots = BehaviorArgParser.getInt(custom, "container-slots", CookingPotLayout.DEFAULT.containerSlots().length);
            layout = CookingPotLayout.custom(inputSlots, pendingOutputSlots, outputSlots, containerSlots);
            customRecipeGroupId = getNullableString(custom, "id");
            titleOverride = getNullableString(custom, "title");
            if (titleOverride == null) {
                titleOverride = getNullableString(custom, "gui-title");
            }
        }
        CookingPotLayout layoutResolved = layout != null ? layout : CookingPotLayout.DEFAULT;
        String recipeGroupResolved = normalizeBlank(customRecipeGroupId);
        String titleResolved = normalizeBlank(titleOverride);
        Property<String> supportProperty = BlockBehaviorFactory.getOptionalProperty(block, SUPPORT_PROPERTY, String.class);
        FarmersDelightPlugin plugin = FarmersDelightPlugin.getInstance();
        if (supportProperty == null) {
            plugin.getLogger()
                    .warning("[FarmersDelight] Block " + block.id() + " is missing the 'support' property"
                            + " — tray and handle entity_renderer switching is disabled for this block.");
        }
        return new CookingPotBlockBehavior(plugin, block, new Config(
                permission,
                openWhileSneaking,
                placeTrayOnOpen,
                supportDisplayEnabled,
                requireNonFullSupport,
                boilSound,
                soupBoilSound,
                soundChance,
                soundVolume,
                soundPitchMin,
                soundPitchMax,
                customDataKey,
                layoutResolved,
                recipeGroupResolved,
                titleResolved,
                handleToggleSound,
                handleToggleSoundVolume,
                handleToggleSoundPitch,
                supportProperty
        ));
    };

    /**
     * CraftEngine skips useOnBlock for a sneaking player who holds an item unless the behavior opts in here,
     * which would make the open-while-sneaking gesture (and the sneaking pass-through that lets a held pot
     * be placed) unreachable.
     */
    @Override
    public boolean canUseOnBlockIfSecondaryUseActive(UseOnContext context, ImmutableBlockState state) {
        return true;
    }

    @Override
    public InteractionResult useOnBlock(UseOnContext context, ImmutableBlockState state) {
        if (context.getPlayer() == null) return InteractionResult.PASS;
        BlockPos pos = context.getClickedPos();
        BlockPosKey posKey = new BlockPosKey(pos);

        Player bukkitPlayer = ItemUtils.getBukkitPlayer(context.getPlayer());
        if (bukkitPlayer == null) return InteractionResult.PASS;

        ItemStack heldItem = ItemUtils.getItemInHand(bukkitPlayer, context.getHand());
        if (bukkitPlayer.isSneaking()
                && (heldItem == null || heldItem.getType().isAir())) {
            HandleManager hm = plugin == null ? null : plugin.getHandleManager();
            if (hm == null) {
                return InteractionResult.PASS;
            }
            // Handle toggling mutates the block, so gate it like the other pot interactions.
            if (!PermissionChecker.check(bukkitPlayer, config.permission())) {
                return InteractionResult.PASS;
            }
            if (!ProtectionChecks.canUse(bukkitPlayer, bukkitPlayer.getWorld().getBlockAt(
                    pos.x(), pos.y(), pos.z()), ProtectionChecks.Feature.COOKING_POT)) {
                return InteractionResult.PASS;
            }
            hm.toggleHandle(bukkitPlayer.getWorld(), pos, bukkitPlayer);
            ItemUtils.swingHand(bukkitPlayer, context.getHand());
            return InteractionResult.SUCCESS_AND_CANCEL;
        }

        if (bukkitPlayer.isSneaking() && !config.openWhileSneaking()) {
            return InteractionResult.PASS;
        }

        // A pot in hand means this click is a placement, not a request to open this pot. CraftEngine asks the
        // block before vanilla gets to place the item, so consuming the click here (the success results below
        // all cancel it) would cancel the placement: without this, a pot could never be placed against another
        // pot. Sneaking keeps the old "open anyway" gesture for operators who enable open-while-sneaking.
        if (placesCookingPot(heldItem) && !bukkitPlayer.isSneaking()) {
            return InteractionResult.PASS;
        }

        if (!PermissionChecker.check(bukkitPlayer, config.permission())) {
            return InteractionResult.PASS;
        }

        World world = bukkitPlayer.getWorld();
        Block targetBlock = world.getBlockAt(pos.x(), pos.y(), pos.z());
        if (!ProtectionChecks.canUse(bukkitPlayer, targetBlock, ProtectionChecks.Feature.COOKING_POT)) {
            return InteractionResult.PASS;
        }

        Map<BlockPosKey, CookingPotBlockEntity> worldEntities = worldBlockEntities.computeIfAbsent(
                world.getUID(), k -> new ConcurrentHashMap<>());

        // Maintain the index only when a new entity is actually created (same as getOrCreateBlockEntity).
        boolean[] created = {false};
        CookingPotBlockEntity blockEntity = worldEntities.computeIfAbsent(posKey, key -> {
            created[0] = true;
            return createBlockEntity(key, world, this);
        });
        if (created[0]) {
            indexAdd(world.getUID(), posKey);
            // Flush parked controller data before the GUI reads this fresh entity. A chunk served back
            // from CraftEngine's chunk cache never re-runs loadCustomData, so a pot whose entity was
            // dropped on chunk unload would otherwise open EMPTY here (its snapshot sits in the
            // controller's pendingSaveData) and a re-deposit would be wiped by that snapshot on the next
            // save. Mirrors the flush in getOrCreateBlockEntity and the hopper getContainer path.
            CustomBlockUtils.notifyControllerChanged(world, posKey, CookingPotBlockEntityController.class,
                    this.controllerId, CookingPotBlockEntityController::loadPendingDataIfReady);
        }
        blockEntity.applyBehavior(this);
        blockEntity.setWorld(world);
        
        TickManager tickManager = plugin.getTickManager();
        if (tickManager != null) {
            tickManager.markActive(world, posKey, TickManager.BlockType.COOKING_POT);
        }

        // A Kaleidoscope recipe item records its own ingredients on the stack: fill the pot from the recording
        // instead of opening the GUI. The fill plan moves nothing unless every check passes.
        if (KaleidoscopeCompat.isRecipeItem(heldItem)) {
            PotIngredientFillPlan.Result outcome = KaleidoscopePotFill.fill(bukkitPlayer, heldItem, blockEntity);
            if (outcome != null) {
                bukkitPlayer.sendMessage(I18n.getComponent(KaleidoscopePotFill.messageKey(outcome), bukkitPlayer));
                if (outcome == PotIngredientFillPlan.Result.FILLED) {
                    ItemUtils.swingHand(bukkitPlayer, context.getHand());
                }
                return InteractionResult.SUCCESS_AND_CANCEL;
            }
        }

        if (handleHeldContainerServing(bukkitPlayer, context.getHand(), world, posKey, blockEntity)) {
            ItemUtils.swingHand(bukkitPlayer, context.getHand());
            return InteractionResult.SUCCESS_AND_CANCEL;
        }

        TrayManager trayManager = plugin.getTrayManager();
        if (config.placeTrayOnOpen() && trayManager != null) {
            trayManager.checkAndPlaceTray(world, pos);
        }

        CookingPotGui gui = new CookingPotGui(
                plugin, 
                blockEntity, 
                this, 
                world,
                posKey.toLocation(world)
        );
        gui.open(bukkitPlayer);

        return InteractionResult.SUCCESS_AND_CANCEL;
    }

    public boolean canPlayerOpen(Player player, Block block) {
        return PermissionChecker.check(player, config.permission())
                && ProtectionChecks.canUse(player, block, ProtectionChecks.Feature.COOKING_POT);
    }

    private boolean handleHeldContainerServing(Player player, InteractionHand hand, World world,
                                               BlockPosKey posKey, CookingPotBlockEntity blockEntity) {
        ItemStack heldItem = ItemUtils.getItemInHand(player, hand);
        if (heldItem == null || heldItem.getType().isAir()) {
            return false;
        }
        if (!blockEntity.doesMealHaveContainer() || !blockEntity.isContainerValid(heldItem)) {
            return false;
        }

        CookingPotBlockEntity.HeldServing taken = blockEntity.useHeldContainerOnPendingMeal(heldItem);
        ItemStack meal = taken == null ? null : taken.item();
        if (meal == null || meal.getType().isAir()) {
            return false;
        }

        if (!ItemDelivery.tryGiveOrDrop(player, posKey.toLocation(world).add(0.5, 0.7, 0.5), meal)) {
            if (!blockEntity.restoreHeldContainerMealAfterFailedDelivery(taken)) {
                plugin.getLogger().severe("Could not restore a held-container meal after delivery was refused at "
                        + posKey + ". Manual recovery is required.");
            }
            saveBlockEntityData(world, posKey);
            return true;
        }

        if (player.getGameMode() != GameMode.CREATIVE) {
            heldItem.setAmount(heldItem.getAmount() - 1);
            if (heldItem.getAmount() <= 0) {
                player.getInventory().setItem(hand == InteractionHand.OFF_HAND
                        ? EquipmentSlot.OFF_HAND : EquipmentSlot.HAND, null);
            }
        }

        if (GameplayCounters.enabled()) {
            GameplayCounters.recordItem(player.getUniqueId(), "farmersdelight:cooking_pot_taken", meal);
        }
        saveBlockEntityData(world, posKey);
        world.playSound(posKey.toLocation(world), Sound.ENTITY_ITEM_PICKUP, 1.0f, 1.0f);
        player.updateInventory();
        return true;
    }

    public boolean checkHeatSource(BlockPos pos, World world) {
        HeatSourceConfig config = plugin.getHeatSourceConfig();
        if (config == null) return false;
        
        Location locationBelow = new Location(world, pos.x(), pos.y() - 1, pos.z());
        Block blockBelow = locationBelow.getBlock();

        if (config.isHeatSource(blockBelow)) {
            return true;
        }

        if (config.isConductor(blockBelow)) {
            Location locationFurtherBelow = new Location(world, pos.x(), pos.y() - 2, pos.z());
            Block blockFurtherBelow = locationFurtherBelow.getBlock();
            return config.isHeatSource(blockFurtherBelow);
        }

        return false;
    }

    @Override
    public void tick(Object thisBlock, Object[] args) {
        // Managed by TickManager.
    }

    @Override
    public void affectNeighborsAfterRemoval(Object thisBlock, Object[] args) {
        handleStateRemoval(args);
    }

    @Override
    public void spawnAfterBreak(Object thisBlock, Object[] args) {
        handleStateRemoval(args);
    }

    private static void handleStateRemoval(Object[] args) {
        if (args == null || args.length < 3) {
            return;
        }
        World world = CraftEngineAdapter.toWorld(args[1]);
        BlockPos pos = CraftEngineAdapter.toBlockPos(args[2]);
        if (world == null || pos == null) {
            return;
        }

        // Force-close any open viewers at this position FIRST, BEFORE the null-entity check: a player/explosion
        // break removes the entity in the CustomBlockBreakEvent path before this removal callback fires, so
        // gating the close on getBlockEntity != null would skip it for the common case and leave a still-open
        // Bukkit Inventory as a free pool of items the viewer can click out (dupe). closeOpenGuisAt only needs
        // the world + coords and is a cheap no-op when no viewer is open at this position.
        CookingPotGui.closeOpenGuisAt(world, pos.x(), pos.y(), pos.z());
        BlockPosKey posKey = new BlockPosKey(pos);
        CookingPotBlockEntity entity = getBlockEntity(world, posKey);
        if (entity == null) {
            return;
        }
        Location drop = new Location(world, pos.x() + 0.5, pos.y() + 0.5, pos.z() + 0.5);
        FarmersDelightPlugin owner = entity.plugin();
        if (owner != null && entity.hasStoredContents()) {
            com.huidu.farmersdelight.storage.StationDropRecovery.archivePot(owner, drop,
                    CookingPotBlockEntityController.saveData(entity));
        } else {
            entity.dropUsedRecipeExperience(drop);
        }
        saveBlockEntityData(world, posKey);
        removeBlockEntity(world, posKey, false);
    }

    @Override
    public Object getContainer(Object thisBlock, Object[] args) {
        if (plugin == null || !plugin.isCookingPotHopperInteractionsEnabled()) {
            return null;
        }
        if (args == null || args.length < 3) {
            return null;
        }

        World world = CraftEngineAdapter.toWorld(args[1]);
        BlockPos pos = CraftEngineAdapter.toBlockPos(args[2]);
        if (world == null || pos == null) {
            return null;
        }
        if (!CustomBlockUtils.ownsBlockRegion(plugin, world, pos)) {
            // Vanilla hopper logic must not reach this store from another region's thread.
            return null;
        }

        CEWorld ceWorld = CustomBlockUtils.getCEWorld(world);
        if (ceWorld == null) {
            return null;
        }

        BlockEntity blockEntity = ceWorld.getBlockEntityAtIfLoaded(pos);
        if (blockEntity == null) {
            return null;
        }
        return blockEntity.controller.let(CookingPotBlockEntityController.class, this.controllerId, controller -> {
            CookingPotBlockEntity entity = getBlockEntity(world, pos);
            if (entity == null) {
                // Native hoppers reach the pot through this injected WorldlyContainerHolder path without
                // going through getOrCreateBlockEntity, so apply parked saved data here too — otherwise
                // the hopper reads/fills an empty shadow and the late apply overwrites its insertions.
                controller.loadPendingDataIfReady();
                // Bind even an empty pot on first access. A delayed setChanged must never create
                // a new entity or select a replacement pot by coordinates.
                entity = getOrCreateBlockEntity(world, new BlockPosKey(pos), this);
            }
            if (entity.hasOutputReservation() || !controller.acceptsLayout(entity.getLayout())) return null;
            controller.refreshFromEntity(entity);
            return controller.container();
        });
    }

    private static String getNullableString(Map<String, Object> arguments, String key) {
        if (!BehaviorArgParser.isPresent(arguments, key)) {
            return null;
        }
        Object raw = BehaviorArgParser.getRaw(arguments, key);
        if (raw instanceof String string && string.isBlank()) {
            return null;
        }
        return BehaviorArgParser.getStringStrict(arguments, key, null).trim();
    }

    /** As getNullableString(Map, String), for a grouped option with a legacy key that is spelled differently. */
    private static String getNullableString(Map<String, Object> arguments, String key, String legacyKey) {
        if (!BehaviorArgParser.isPresent(arguments, key, legacyKey)) {
            return null;
        }
        Object raw = BehaviorArgParser.getRaw(arguments, key, legacyKey);
        if (raw instanceof String string && string.isBlank()) {
            return null;
        }
        return BehaviorArgParser.getStringStrict(arguments, key, legacyKey, null).trim();
    }

    // The oldest flat form of the handle sound was the section name holding the sound itself
    // ("handle-toggle-sound: <sound id>", with "handle-toggle-sound-volume"/"-pitch" beside it), so a scalar
    // there is still read as the sound; the grouped form keeps the sound under "sound:". Package-private so the
    // argument test can cover all three spellings without a live block definition.
    static String handleToggleSoundArgument(Map<String, Object> arguments) {
        if (!BehaviorArgParser.isPresent(arguments, "handle-toggle-sound.sound")) {
            Object scalar = BehaviorArgParser.getRaw(arguments, "handle-toggle-sound");
            if (scalar instanceof String text && !text.isBlank()) {
                return text.trim();
            }
        }
        return BehaviorArgParser.getArgumentString(arguments,
                "handle-toggle-sound.sound", "minecraft:block.lantern.place");
    }

    private static Double getNullableDouble(Map<String, Object> arguments, String key) {
        return BehaviorArgParser.isPresent(arguments, key)
                ? (double) BehaviorArgParser.getDouble(arguments, key, 0.0D)
                : null;
    }

    private static Object getArgument(Map<String, Object> arguments, String key) {
        if (arguments == null) {
            return null;
        }
        return arguments.get(key);
    }

    private static Map<String, Object> getMap(Map<String, Object> arguments) {
        Object value = getArgument(arguments, "custom");
        if (value instanceof ConfigSection section) {
            return section.values();
        }
        if (value != null) {
            return BehaviorArgParser.getSection(arguments, "custom");
        }
        return null;
    }

    private static String normalizeBlank(String value) {
        return ItemUtils.normalizeBlank(value);
    }
}
