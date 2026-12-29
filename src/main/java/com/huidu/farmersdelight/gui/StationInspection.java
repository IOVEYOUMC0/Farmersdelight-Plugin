package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.PluginAccess;
import com.huidu.farmersdelight.api.block.FarmersDelightStation;
import com.huidu.farmersdelight.api.recipe.JumpTarget;
import com.huidu.farmersdelight.block.behavior.CookingPotBlockBehavior;
import com.huidu.farmersdelight.block.behavior.SkilletBlockBehavior;
import com.huidu.farmersdelight.block.behavior.StoveCookingBlockBehavior;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.manager.StationProgress;
import com.huidu.farmersdelight.manager.StoveData;
import com.huidu.farmersdelight.recipe.CuttingBoardRecipe;
import com.huidu.farmersdelight.recipe.RecipeDiscoveryManager;
import com.huidu.farmersdelight.util.CustomBlockUtils;
import com.huidu.farmersdelight.util.ItemUtils;
import com.huidu.farmersdelight.util.StationTypes;
import com.huidu.farmersdelight.util.compat.ProtectionChecks;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.momirealms.craftengine.bukkit.api.event.CustomBlockInteractEvent;
import net.momirealms.craftengine.core.block.ImmutableBlockState;
import net.momirealms.craftengine.core.entity.player.InteractionHand;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/** Short, explicitly requested read-only queries. Reject a ray at the first unloaded or foreign chunk. */
public final class StationInspection implements Listener {
    private final FarmersDelightPlugin plugin;
    private volatile String tool;
    private volatile int range;
    private volatile boolean stations;

    public StationInspection(FarmersDelightPlugin plugin) {
        this.plugin = plugin;
    }

    public boolean stationsEnabled() { return stations; }

    public void reload() {
        close();
        stations = plugin.getConfigBoolean(true, "station-inspection.enabled");
        range = Math.clamp(plugin.getConfig().getLong("station-inspection.max-distance", 5), 1, 8);
        if (plugin.getConfigBoolean(false, "crop-inspection.enabled")) {
            String configured = plugin.getConfig().getString("crop-inspection.tool", "minecraft:stick").trim();
            if (configured.isEmpty()) return;
            tool = configured;
            plugin.getServer().getPluginManager().registerEvents(this, plugin);
        }
    }

    public void close() {
        if (tool != null) HandlerList.unregisterAll(this);
        tool = null;
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onInspect(CustomBlockInteractEvent event) {
        String match = tool;
        if (match == null || event.action() != CustomBlockInteractEvent.Action.RIGHT_CLICK
                || event.hand() != InteractionHand.MAIN_HAND) return;
        Player player = event.player();
        if (!plugin.scheduler().isOwnedByCurrentRegion(player) || !player.isSneaking()
                || !player.hasPermission("farmersdelight.use.crop_inspection")
                || !ItemUtils.matchesItemId(player.getInventory().getItemInMainHand(), match)) return;
        Block block = event.bukkitBlock();
        if (block.getWorld() != player.getWorld() || !resident(block.getLocation())
                || !withinReach(player.getEyeLocation(), block.getX(), block.getY(), block.getZ(), range)) return;
        var state = CustomBlockUtils.getStateIfResident(block);
        if (state != null && state == event.blockState() && CropInspection.show(plugin, player, block, state)) {
            event.setCancelled(true);
        }
    }

    static boolean withinReach(Location eye, int x, int y, int z, int distance) {
        double dx = eye.getX() - Math.clamp(eye.getX(), x, x + 1.0);
        double dy = eye.getY() - Math.clamp(eye.getY(), y, y + 1.0);
        double dz = eye.getZ() - Math.clamp(eye.getZ(), z, z + 1.0);
        return dx * dx + dy * dy + dz * dz <= distance * distance;
    }

    private boolean resident(Location location) {
        var world = location.getWorld();
        return location.getBlockY() >= world.getMinHeight() && location.getBlockY() < world.getMaxHeight()
                && plugin.scheduler().isOwnedByCurrentRegion(location)
                && world.isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4);
    }

    public void inspect(Player player) {
        if (!plugin.scheduler().isOwnedByCurrentRegion(player) || !player.isOnline()) return;
        var hit = target(player.getEyeLocation(), range, this::resident, at -> {
            Block block = at.getBlock();
            return block.getType().isAir() || block.isLiquid();
        });
        if (hit != null) {
            Block block = hit.getBlock();
            var state = CustomBlockUtils.getStateIfResident(block);
            var type = StationTypes.of(state);
            if (type != null) {
                if (stations) showStation(player, block, state, type);
                else player.sendMessage(text(player, "empty"));
                return;
            }
            if (CropInspection.show(plugin, player, block, state)) return;
        }
        player.sendMessage(text(player, "empty"));
    }

    // Step across exact voxel boundaries. A fixed step may miss a thin corner of a blocking cell.
    // The owner/load check always precedes the first read of a new block.
    static Location target(Location eye, int range, Predicate<Location> resident, Predicate<Location> transparent) {
        var direction = eye.getDirection();
        double dx = direction.getX(), dy = direction.getY(), dz = direction.getZ();
        int x = eye.getBlockX(), y = eye.getBlockY(), z = eye.getBlockZ();
        double tx = firstBoundary(eye.getX(), x, dx), ty = firstBoundary(eye.getY(), y, dy),
                tz = firstBoundary(eye.getZ(), z, dz);
        double sx = Math.abs(1 / dx), sy = Math.abs(1 / dy), sz = Math.abs(1 / dz);
        var cursor = eye.clone();
        for (int visited = 0; visited <= 3 * (range + 1); visited++) {
            cursor.setX(x);
            cursor.setY(y);
            cursor.setZ(z);
            if (!resident.test(cursor)) return null;
            if (!transparent.test(cursor)) return cursor;
            double next = Math.min(tx, Math.min(ty, tz));
            if (!(next <= range)) return null;
            if (tx == next) { x += dx > 0 ? 1 : -1; tx += sx; }
            if (ty == next) { y += dy > 0 ? 1 : -1; ty += sy; }
            if (tz == next) { z += dz > 0 ? 1 : -1; tz += sz; }
        }
        return null;
    }

    private static double firstBoundary(double eye, int block, double direction) {
        if (direction == 0) return Double.POSITIVE_INFINITY;
        return ((direction > 0 ? block + 1.0 : block) - eye) / direction;
    }

    private void showStation(Player player, Block block, ImmutableBlockState state, FarmersDelightStation type) {
        var feature = ProtectionChecks.Feature.valueOf(type.name());
        String key = type.name().toLowerCase(Locale.ROOT);
        var pot = CustomBlockUtils.getBehavior(state, CookingPotBlockBehavior.class);
        var skillet = CustomBlockUtils.getBehavior(state, SkilletBlockBehavior.class);
        boolean allowed = switch (type) {
            case COOKING_POT -> pot != null && pot.canPlayerOpen(player, block);
            case SKILLET -> skillet != null && skillet.canInspect(player);
            case STOVE, CUTTING_BOARD -> player.hasPermission("farmersdelight.use." + key);
        };
        if (allowed && type != FarmersDelightStation.COOKING_POT) {
            allowed = ProtectionChecks.canUse(player, block, feature) && ProtectionChecks.canBuild(player, block, feature);
        }
        if (!allowed) {
            player.sendMessage(I18n.getComponent("general.no_permission", player));
            return;
        }
        Location location = block.getLocation();
        if (!player.isOnline() || player.getWorld() != block.getWorld() || !resident(location)
                || !withinReach(player.getEyeLocation(), block.getX(), block.getY(), block.getZ(), range)
                || CustomBlockUtils.getStateIfResident(block) != state) return;
        player.sendMessage(text(player, key));
        switch (type) {
            case COOKING_POT -> {
                var recipes = plugin.getCookingPotRecipes();
                String group = pot.getCustomRecipeGroupId();
                boolean custom = group != null && !group.isBlank();
                counts(player, pot.getLayout().inputSlots().length, recipes.getSortedRecipes(group).size(),
                        custom ? null : "cooking_pot");
                if (custom && RecipeAccess.permitted(player)) player.sendMessage(text(player, "local_recipes"));
                heat(player, block, true);
                var entity = CookingPotBlockBehavior.getBlockEntity(location);
                if (entity == null || entity.isInventoryLocked()
                        || !java.util.Objects.equals(group, entity.getRecipeGroupId())) return;
                var recipe = entity.getCurrentRecipe();
                var discovery = plugin.getRecipeDiscoveryManager();
                if (recipe != null && recipes.getRecipe(group, recipe.id()) == recipe
                        && RecipeAccess.permitted(player) && discovery != null && discovery.isUnlocked(
                        player.getUniqueId(), RecipeDiscoveryManager.TYPE_COOKING_POT, recipe.id())) {
                    progress(player, new StationProgress(recipe.getResult(), entity.getCookingProgress(),
                            entity.getCookingDuration(), null));
                }
                var serving = entity.servingStatus();
                if (serving.missingContainer()) player.sendMessage(text(player, "missing_container"));
                if (serving.outputFull()) player.sendMessage(text(player, "full"));
            }
            case CUTTING_BOARD -> {
                var recipes = plugin.getCuttingBoardRecipes().capturePublished();
                counts(player, 1, recipes.recipes().size(), "cutting_board");
                player.sendMessage(text(player, "board_hoppers"));
                if (RecipeAccess.permitted(player)) {
                    String examples = toolExamples(recipes.sortedRecipes(), recipe -> RecipeAccess.canView(player,
                            new JumpTarget(RecipeDiscoveryManager.TYPE_CUTTING_BOARD, recipe.id())));
                    if (!examples.isEmpty()) player.sendMessage(text(player, "tools").append(Component.text(examples)));
                }
            }
            case SKILLET -> {
                var manager = plugin.getSkilletManager();
                if (manager == null) return;
                counts(player, 1, manager.campfireRecipes().recipeCount(), null);
                heat(player, block, plugin.isSkilletConductorsAllowed());
                player.sendMessage(text(player, "personal"));
                var current = manager.inspection(location, player.getUniqueId());
                if (current != null) progress(player, current);
            }
            case STOVE -> {
                var manager = plugin.getStoveManager();
                if (manager == null) return;
                counts(player, StoveData.SLOT_COUNT, manager.recipeCount(), null);
                boolean lit = CustomBlockUtils.getBehavior(state, StoveCookingBlockBehavior.class).isLit(state);
                player.sendMessage(text(player, lit ? "heated" : "no_heat"));
                player.sendMessage(text(player, "personal"));
                for (var current : manager.inspection(location, player.getUniqueId())) progress(player, current);
            }
        }
    }

    private void heat(Player player, Block block, boolean conductors) {
        var heat = plugin.getHeatSourceConfig();
        if (heat == null) return;
        boolean heated = block.getY() > block.getWorld().getMinHeight()
                && heat.heatsStation(block.getRelative(0, -1, 0), conductors);
        player.sendMessage(text(player, heated ? "heated" : "no_heat"));
    }

    // Bound the preview. Never advertise a tool from a locked recipe or drop its exclusion rules.
    static String toolExamples(List<CuttingBoardRecipe> recipes, Predicate<CuttingBoardRecipe> visible) {
        return recipes.stream().limit(32).filter(visible).flatMap(recipe -> recipe.tools().stream().limit(8))
                .filter(tool -> tool.excludedItems().isEmpty() && tool.excludedTags().isEmpty())
                .map(tool -> (tool.tag() ? "#" : "") + tool.key()).distinct().limit(6)
                .collect(Collectors.joining(", "));
    }

    private static void counts(Player player, int slots, int recipes, String station) {
        Component line = text(player, "slots").append(Component.text(slots)).appendSpace();
        if (RecipeAccess.permitted(player)) {
            line = line.append(text(player, "recipes")).append(Component.text(recipes));
            if (station != null) line = line.appendSpace().append(text(player, "browse")
                    .clickEvent(ClickEvent.runCommand("/fd recipe " + station)));
        }
        player.sendMessage(line);
    }

    private static void progress(Player player, StationProgress data) {
        if (data.duration() <= 0 || data.result() == null || data.result().isEmpty()) return;
        player.sendMessage(ItemUtils.getDisplayComponent(data.result(), player).appendSpace()
                .append(Component.text(data.percent() + "%  " + data.remainingSeconds())).append(text(player, "seconds")));
    }

    static Component text(Player player, String key) {
        return I18n.getComponent("inspect." + key, player);
    }

    public static List<Component> knifeInfo(Player player, ItemStack item) {
        var plugin = PluginAccess.pluginOrNull();
        if (plugin == null || !plugin.isKnife(item)) return List.of();
        var lines = new ArrayList<Component>();
        var board = plugin.getCuttingBoardRecipes();
        if (board != null && RecipeAccess.permitted(player)) {
            var ids = board.getRecipes().values().stream().filter(r -> board.acceptsTool(r, item))
                    .filter(r -> RecipeAccess.canView(player, new JumpTarget(RecipeDiscoveryManager.TYPE_CUTTING_BOARD, r.id())))
                    .map(r -> r.id()).toList();
            lines.add(text(player, "cuts").append(Component.text(ids.size())));
            ids.stream().limit(6).forEach(id -> lines.add(Component.text(id)));
        }
        var drops = plugin.getKnifeDrops();
        if (drops != null) drops.getDropRules().values().stream().filter(rule -> drops.isDropTool(item, rule)).limit(8)
                .forEach(rule -> lines.add(text(player, "drop").append(Component.text(rule.entityType() + " → " + rule.normalItem()))));
        item.getEnchantments().forEach((enchantment, level) -> lines.add(enchantment.displayName(level)));
        return List.copyOf(lines);
    }
}
