package com.huidu.farmersdelight.block.behavior;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.tag.FarmersDelightTags;
import com.huidu.farmersdelight.util.CustomBlockUtils;
import com.huidu.farmersdelight.util.compat.CraftEngineAdapter;
import net.momirealms.craftengine.bukkit.block.behavior.BukkitBlockBehavior;
import net.momirealms.craftengine.core.block.BlockDefinition;
import net.momirealms.craftengine.core.util.Key;
import net.momirealms.craftengine.core.world.BlockPos;
import net.momirealms.craftengine.proxy.minecraft.core.DirectionProxy;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.type.Campfire;

/** Extends the native campfire signal state to tagged CraftEngine supports. */
public final class CampfireSignalSmokeBehavior extends BukkitBlockBehavior {
    private static final Key SIGNAL_SUPPORT = Key.of(FarmersDelightTags.BLOCK_CAMPFIRE_SIGNAL_SMOKE);
    private final FarmersDelightPlugin plugin;

    public CampfireSignalSmokeBehavior(BlockDefinition block, FarmersDelightPlugin plugin) {
        super(block);
        this.plugin = plugin;
    }

    @Override
    public void onPlace(Object thisBlock, Object[] args) {
        queueRefresh(args[1], args[2]);
    }

    @Override
    public void affectNeighborsAfterRemoval(Object thisBlock, Object[] args) {
        queueRefresh(args[1], args[2]);
    }

    @Override
    public Object updateShape(Object thisBlock, Object[] args) {
        // The block above may have been placed on an existing bale.
        if (args[updateShape$direction] == DirectionProxy.UP) {
            queueRefresh(args[updateShape$level], args[updateShape$blockPos]);
        }
        return args[0];
    }

    private void queueRefresh(Object level, Object blockPos) {
        if (!plugin.isEnabled()) {
            return;
        }
        World world = CraftEngineAdapter.toWorld(level);
        BlockPos pos = CraftEngineAdapter.toBlockPos(blockPos);
        if (world == null || pos == null || pos.y() + 1 >= world.getMaxHeight()) {
            return;
        }
        int chunkX = pos.x() >> 4;
        int chunkZ = pos.z() >> 4;
        if (!Bukkit.isOwnedByCurrentRegion(world, chunkX, chunkZ)
                || !world.isChunkLoaded(chunkX, chunkZ)
                || !isCampfire(world.getBlockAt(pos.x(), pos.y() + 1, pos.z()))) {
            return;
        }
        // Vanilla's downward shape update may overwrite signal_fire during this change.
        // Run after it, on the owner of the shared chunk, and resolve the final support.
        plugin.scheduler().runLaterAt(new Location(world, pos.x(), pos.y() + 1, pos.z()), () -> {
            if (world.isChunkLoaded(chunkX, chunkZ)) {
                refresh(world, pos);
            }
        }, 1L);
    }

    private static void refresh(World world, BlockPos pos) {
        Block block = world.getBlockAt(pos.x(), pos.y() + 1, pos.z());
        if (!(block.getBlockData() instanceof Campfire campfire) || CustomBlockUtils.getState(block) != null) {
            return;
        }
        Block support = world.getBlockAt(pos.x(), pos.y(), pos.z());
        var customSupport = CustomBlockUtils.getState(support);
        boolean signal = customSupport == null ? support.getType() == Material.HAY_BLOCK
                : customSupport.settings().tags().contains(SIGNAL_SUPPORT);
        if (campfire.isSignalFire() != signal) {
            campfire.setSignalFire(signal);
            block.setBlockData(campfire, false);
        }
    }

    private static boolean isCampfire(Block block) {
        Material type = block.getType();
        return type == Material.CAMPFIRE || type == Material.SOUL_CAMPFIRE;
    }
}
