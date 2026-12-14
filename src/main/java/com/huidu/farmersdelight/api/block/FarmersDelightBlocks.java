package com.huidu.farmersdelight.api.block;

import com.huidu.farmersdelight.api.content.BlockStateRef;
import com.huidu.farmersdelight.api.content.ContentId;
import com.huidu.farmersdelight.api.rule.StationRule;
import com.huidu.farmersdelight.api.rule.StationRules;
import com.huidu.farmersdelight.api.PluginAccess;
import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.block.behavior.CookingPotBlockBehavior;
import com.huidu.farmersdelight.block.behavior.CookingPotBlockEntity;
import com.huidu.farmersdelight.block.behavior.CuttingBoardBlockBehavior;
import com.huidu.farmersdelight.block.behavior.CuttingBoardBlockEntity;
import com.huidu.farmersdelight.block.behavior.SkilletBlockBehavior;
import com.huidu.farmersdelight.block.behavior.StoveCookingBlockBehavior;
import com.huidu.farmersdelight.recipe.CookingPotRecipe;
import com.huidu.farmersdelight.util.BlockPosKey;
import com.huidu.farmersdelight.util.CustomBlockUtils;
import net.momirealms.craftengine.core.block.ImmutableBlockState;
import net.momirealms.craftengine.core.block.property.Property;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.jetbrains.annotations.ApiStatus;

@ApiStatus.Experimental
public final class FarmersDelightBlocks {

    private FarmersDelightBlocks() {
    }

    public static String blockIdOf(Block block) {
        return CustomBlockUtils.getId(state(block));
    }

    /** Neutral-id counterpart of blockIdOf(Block). */
    public static ContentId blockId(Block block) {
        return ContentId.parseOrNull(blockIdOf(block));
    }

    /**
     * Neutral state descriptor for a custom block. Returns null for non-CE/empty blocks; property
     * values use CraftEngine's canonical names so addon config can compare them without CE types.
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static BlockStateRef blockState(Block block) {
        ImmutableBlockState state = state(block);
        if (state == null || state.isEmpty()) {
            return null;
        }
        ContentId id = ContentId.parseOrNull(CustomBlockUtils.getId(state));
        if (id == null) {
            return null;
        }
        java.util.Map<String, String> properties = new java.util.LinkedHashMap<>();
        state.propertyEntries().forEach((property, value) -> {
            if (property != null && value != null) {
                properties.put(property.name(), Property.formatValue((Property) property, (Comparable) value));
            }
        });
        return BlockStateRef.of(id, properties);
    }

    public static String stationIdOf(Block block) {
        if (!owned(block)) {
            return null;
        }
        ImmutableBlockState state = state(block);
        String builtin = stationOf(state) == null ? null : CustomBlockUtils.getId(state);
        if (builtin != null) {
            return builtin;
        }
        StationRule rule = StationRules.matching(block);
        return rule == null ? null : rule.id().value();
    }

    /** Neutral-id counterpart of stationIdOf(Block); null for non-stations. */
    public static ContentId stationId(Block block) {
        return ContentId.parseOrNull(stationIdOf(block));
    }

    /** The custom-station rule that owns this block, or null for built-in stations/non-stations. */
    public static StationRule stationRule(Block block) {
        return owned(block) ? StationRules.matching(block) : null;
    }

    public static boolean isStation(Block block) {
        if (!owned(block)) {
            return false;
        }
        return stationOf(state(block)) != null || StationRules.matching(block) != null;
    }

    public static FarmersDelightStation stationOf(Block block) {
        return owned(block) ? stationOf(state(block)) : null;
    }

    public static CookingPotSnapshot cookingPot(Block block) {
        if (!available() || !owned(block)
                || stationOf(state(block)) != FarmersDelightStation.COOKING_POT) {
            return null;
        }
        CookingPotBlockEntity entity = CookingPotBlockBehavior.getBlockEntity(block.getLocation());
        if (entity == null) {
            return null;
        }
        CookingPotRecipe recipe = entity.getCurrentRecipe();
        return new CookingPotSnapshot(
                blockLocation(block),
                entity.getIngredientSlots(),
                entity.getContainerItem(),
                entity.getMealDisplayItem(),
                entity.getPendingOutputItem(),
                recipe == null ? null : recipe.getId(),
                entity.getCookingProgress(),
                entity.getCookingDuration(),
                entity.getRemainingTime(),
                entity.hasHeatSource());
    }

    public static CuttingBoardSnapshot cuttingBoard(Block block) {
        if (!available() || !owned(block)
                || stationOf(state(block)) != FarmersDelightStation.CUTTING_BOARD) {
            return null;
        }
        World world = block.getWorld();
        CuttingBoardBlockEntity entity =
                CuttingBoardBlockBehavior.getBlockEntity(world, new BlockPosKey(block.getX(), block.getY(), block.getZ()));
        if (entity == null) {
            return null;
        }
        return new CuttingBoardSnapshot(blockLocation(block), entity.getStoredItem(), entity.isItemCarved());
    }

    public static SkilletSnapshot skillet(Block block) {
        FarmersDelightPlugin plugin = plugin();
        if (plugin == null || !owned(block) || stationOf(state(block)) != FarmersDelightStation.SKILLET
                || plugin.getSkilletManager() == null) {
            return null;
        }
        return plugin.getSkilletManager().snapshot(block.getLocation());
    }

    public static StoveSnapshot stove(Block block) {
        FarmersDelightPlugin plugin = plugin();
        if (plugin == null || !owned(block) || stationOf(state(block)) != FarmersDelightStation.STOVE
                || plugin.getStoveManager() == null) {
            return null;
        }
        return plugin.getStoveManager().snapshot(block.getLocation());
    }

    private static FarmersDelightStation stationOf(ImmutableBlockState state) {
        if (state == null || state.isEmpty()) {
            return null;
        }
        if (CustomBlockUtils.hasBehavior(state, CookingPotBlockBehavior.class)) {
            return FarmersDelightStation.COOKING_POT;
        }
        if (CustomBlockUtils.hasBehavior(state, CuttingBoardBlockBehavior.class)) {
            return FarmersDelightStation.CUTTING_BOARD;
        }
        if (CustomBlockUtils.hasBehavior(state, SkilletBlockBehavior.class)) {
            return FarmersDelightStation.SKILLET;
        }
        if (CustomBlockUtils.hasBehavior(state, StoveCookingBlockBehavior.class)) {
            return FarmersDelightStation.STOVE;
        }
        return null;
    }

    private static ImmutableBlockState state(Block block) {
        return owned(block) ? CustomBlockUtils.getState(block) : null;
    }

    private static boolean owned(Block block) {
        if (block == null) {
            return false;
        }
        FarmersDelightPlugin plugin = plugin();
        var scheduler = plugin == null ? null : plugin.scheduler();
        return scheduler != null && (!scheduler.isFolia() || Bukkit.isOwnedByCurrentRegion(block));
    }

    private static Location blockLocation(Block block) {
        return new Location(block.getWorld(), block.getX(), block.getY(), block.getZ());
    }

    private static FarmersDelightPlugin plugin() {
        return PluginAccess.pluginOrNull();
    }

    private static boolean available() {
        return PluginAccess.isAvailable();
    }
}
