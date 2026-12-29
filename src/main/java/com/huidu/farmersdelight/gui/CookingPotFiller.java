package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.config.DebugCategory;
import com.huidu.farmersdelight.recipe.RecipeDiscoveryManager;
import com.huidu.farmersdelight.block.behavior.CookingPotBlockBehavior;
import com.huidu.farmersdelight.block.behavior.CookingPotBlockEntity;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.manager.TickManager;
import com.huidu.farmersdelight.recipe.CookingPotRecipe;
import com.huidu.farmersdelight.recipe.CookingPotRecipeManager;
import com.huidu.farmersdelight.recipe.RecipeIngredient;
import com.huidu.farmersdelight.util.ItemUtils;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;

// One recipe view is bound to the pot instance from which it was opened.
final class CookingPotFiller {

    private final FarmersDelightPlugin plugin;
    private final Location cookingPotLocation;
    private final String recipeGroupId;
    private final CookingPotBlockEntity origin;

    CookingPotFiller(FarmersDelightPlugin plugin, Location cookingPotLocation, String recipeGroupId,
                     CookingPotBlockEntity origin) {
        this.plugin = plugin;
        this.cookingPotLocation = cookingPotLocation;
        this.recipeGroupId = recipeGroupId;
        this.origin = origin;
    }

    FillResult fillFromInventory(Player player, PotFillPlan.Mode mode, CookingPotRecipe recipe, BooleanSupplier active) {
        TickManager manager = plugin.getTickManager();
        var timing = manager == null ? null : manager.recipeFillTiming();
        if (timing == null) return fill(player, mode, recipe, active);
        long start = System.nanoTime();
        try {
            return fill(player, mode, recipe, active);
        } finally {
            timing.record(System.nanoTime() - start);
        }
    }

    private boolean valid(Player player, CookingPotRecipe recipe) {
        return origin != null && recipe != null && cookingPotLocation != null
                && plugin.scheduler().isOwnedByCurrentRegion(player) && player.isOnline()
                && cookingPotLocation.isWorldLoaded()
                && plugin.scheduler().isOwnedByCurrentRegion(cookingPotLocation)
                && player.getWorld() == cookingPotLocation.getWorld()
                && player.getWorld().isChunkLoaded(cookingPotLocation.getBlockX() >> 4, cookingPotLocation.getBlockZ() >> 4)
                && player.getLocation().distanceSquared(cookingPotLocation) <= 64
                && !origin.isInventoryLocked()
                && CookingPotBlockBehavior.getBlockEntity(cookingPotLocation) == origin
                && Objects.equals(recipeGroupId, origin.getRecipeGroupId())
                && plugin.getCookingPotRecipes().getRecipe(recipeGroupId, recipe.getId()) == recipe
                && plugin.getRecipeDiscoveryManager().isUnlocked(player.getUniqueId(),
                        RecipeDiscoveryManager.TYPE_COOKING_POT, recipe.getId());
    }

    PotRepeat drawRepeat(Player player, Inventory inventory, int slot, GuiConfig.GuiItem configured) {
        if (slot < 0 || slot >= inventory.getSize()) return null;
        var target = PotRepeat.last(player.getUniqueId());
        if (target == null || !RecipeAccess.permitted(player)) return null;
        var recipes = plugin.getCookingPotRecipes();
        long generation = recipes.recipeGeneration();
        var recipe = target.resolve(recipes, recipeGroupId);
        if (!valid(player, recipe)) return null;
        var behavior = CookingPotBlockBehavior.getBlockBehavior(cookingPotLocation);
        if (behavior == null || !behavior.canPlayerOpen(player, cookingPotLocation.getBlock())) return null;
        var container = recipe.getContainer();
        if (recipe.needsContainer() && (container == null || container.isEmpty())) return null;
        var bag = player.getInventory();
        long version = origin.getInventoryVersion();
        var checked = PotFillValidation.planFill(recipes, generation, recipeGroupId, recipe, PotFillPlan.Mode.ALL,
                origin.getLayout(), origin.getInventory(), bag.getStorageContents(), bag.getMaxStackSize(),
                recipe.needsContainer() ? item -> CookingPotBlockEntity.isSameContainer(container, item) : null,
                IngredientPolicy.forPlayer(player));
        int count = checked.plan() == null ? 0 : checked.plan().batches();
        inventory.setItem(slot, PotRepeat.icon(configured, player, recipe, count));
        return new PotRepeat(target, generation, version, slot);
    }

    FillResult repeat(Player player, PotRepeat button, PotFillPlan.Mode mode, BooleanSupplier active) {
        var recipes = plugin.getCookingPotRecipes();
        var recipe = button.target().resolve(recipes, recipeGroupId);
        if (mode == null || mode == PotFillPlan.Mode.PARTIAL || !valid(player, recipe)
                || !RecipeAccess.permitted(player) || !active.getAsBoolean()
                || !button.current(player.getUniqueId(), recipes.recipeGeneration(), origin.getInventoryVersion())) {
            return notice(player, I18n.getComponent("pot-repeat.stale", player));
        }
        return fillFromInventory(player, mode, recipe, () -> active.getAsBoolean() && RecipeAccess.permitted(player)
                && button.current(player.getUniqueId(), recipes.recipeGeneration(), origin.getInventoryVersion()));
    }

    private FillResult fill(Player player, PotFillPlan.Mode mode, CookingPotRecipe recipe, BooleanSupplier active) {
        CookingPotRecipeManager recipes = plugin.getCookingPotRecipes();
        long generation = recipes.recipeGeneration();
        if (!valid(player, recipe)) return unavailable(player);
        var behavior = CookingPotBlockBehavior.getBlockBehavior(cookingPotLocation);
        if (behavior == null || !behavior.canPlayerOpen(player, cookingPotLocation.getBlock())) return unavailable(player);
        debug(() -> "start recipe=" + recipe.getId() + ", mode=" + mode + ", before=" + summarizePot(origin));

        long version = origin.getInventoryVersion();
        var layout = origin.getLayout();
        ItemStack[] pot = origin.getInventory();
        var inventory = player.getInventory();
        ItemStack[] before = inventory.getStorageContents();
        for (int i = 0; i < before.length; i++) {
            if (before[i] != null) before[i] = before[i].clone();
        }
        ItemStack container = recipe.getContainer();
        if (recipe.needsContainer() && (container == null || container.isEmpty())) return unavailable(player);
        Predicate<ItemStack> acceptsContainer = recipe.needsContainer()
                ? item -> CookingPotBlockEntity.isSameContainer(container, item) : null;
        var policy = IngredientPolicy.forPlayer(player);
        var checked = PotFillValidation.planFill(recipes, generation, recipeGroupId, recipe, mode, layout, pot, before,
                inventory.getMaxStackSize(), acceptsContainer, policy);
        if (checked.conflict() != null) return conflict(player, checked.conflict());
        var plan = checked.plan();
        if (plan == null) return notice(player, I18n.getComponent(recipe.getIngredients().stream().anyMatch(policy::strict)
                ? "ingredient-choice.strict-failed" : "gui.recipe.fill_check", player));
        switch (plan.status()) {
            case PROTECTED -> { return notice(player, I18n.getComponent("ingredient-choice.protected-pot", player)); }
            case MISSING -> {
                if (plan.missing().stream().anyMatch(policy::strict)) {
                    return notice(player, I18n.getComponent("ingredient-choice.strict-failed", player));
                }
                return missing(player, plan);
            }
            case INVENTORY_FULL -> {
                Component message = I18n.getComponent("gui.recipe.inventory_full", player);
                player.sendActionBar(message);
                return new FillResult(false, FillButtonState.INVENTORY_FULL, message);
            }
            case POT_FULL -> { return notice(player, I18n.getComponent("gui.recipe.input_full", player)); }
            case READY -> { }
        }

        if (!valid(player, recipe) || !behavior.canPlayerOpen(player, cookingPotLocation.getBlock())
                || !active.getAsBoolean() || !policy.isCurrent()
                || plugin.getCookingPotRecipes() != recipes || recipes.recipeGeneration() != generation
                || !behavior.commitRecipeFill(origin, version, plan.pot(), inventory, before, plan.storage())) {
            player.updateInventory();
            return notice(player, I18n.getComponent("gui.recipe.fill_check", player));
        }
        try {
            origin.tryMovePendingToOutput();
            activateAfterFill(origin);
        } finally {
            CookingPotBlockBehavior.saveBlockEntityData(origin.getWorld(), origin.getPosKey());
        }
        debug(() -> "filled recipe=" + recipe.getId() + ", moved=" + plan.moved()
                + ", returned=" + plan.returned() + ", after=" + summarizePot(origin));
        if (!plan.missing().isEmpty()) return missing(player, plan);
        PotRepeat.remember(player.getUniqueId(), recipeGroupId, recipe, recipes, plan);
        if (plan.returned() > 0) player.sendActionBar(returned(player, plan.returned()));
        if (acceptsContainer != null && Arrays.stream(layout.containerSlots())
                .mapToObj(origin::getInventorySlot).noneMatch(acceptsContainer)) {
            player.sendMessage(I18n.getComponent("gui.recipe.need_container", player)
                    .replaceText(builder -> builder.matchLiteral("{item}")
                            .replacement(ItemUtils.getTranslatableDisplayComponent(container))));
        }
        player.updateInventory();
        return new FillResult(true, FillButtonState.FILLED, null);
    }

    private FillResult conflict(Player player, CookingPotRecipe winner) {
        boolean visible = plugin.getCookingPotRecipes().getRecipe(recipeGroupId, winner.getId()) == winner
                && plugin.getRecipeDiscoveryManager().isUnlocked(player.getUniqueId(),
                RecipeDiscoveryManager.TYPE_COOKING_POT, winner.getId());
        Component name = visible
                ? ItemUtils.getDisplayComponent(winner.getResult(), player)
                : Component.text(I18n.get("gui.recipe.unknown", player));
        Component message = I18n.getComponent("gui.recipe.recipe_conflict", player)
                .replaceText(builder -> builder.matchLiteral("{recipe}").replacement(name));
        player.sendActionBar(message);
        return new FillResult(false, FillButtonState.CHECK, message);
    }

    private Component returned(Player player, int count) {
        return I18n.getComponent("gui.recipe.returned", player, Map.of("count", String.valueOf(count)));
    }

    private FillResult missing(Player player, PotFillPlan<RecipeIngredient> plan) {
        var names = plan.missing().stream().map(this::ingredientLabel)
                .collect(Collectors.groupingBy(name -> name, LinkedHashMap::new, Collectors.counting()))
                .entrySet().stream().map(e -> e.getKey().append(Component.text(" ×" + e.getValue()))).toList();
        Component summary = Component.join(JoinConfiguration.separator(Component.text(", ")), names);
        Component notice = I18n.getComponent(plan.moved() == 0 ? "gui.recipe.not_filled" : "gui.recipe.partial_fill",
                        player, Map.of("moved", String.valueOf(plan.moved())))
                .replaceText(builder -> builder.matchLiteral("{missing}").replacement(summary));
        if (plan.returned() > 0) notice = returned(player, plan.returned()).append(Component.space()).append(notice);
        player.sendActionBar(notice);
        return new FillResult(false, FillButtonState.MISSING_INGREDIENTS, notice);
    }

    private void activateAfterFill(CookingPotBlockEntity entity) {
        if (entity == null || cookingPotLocation == null || cookingPotLocation.getWorld() == null) {
            return;
        }
        World world = cookingPotLocation.getWorld();
        TickManager tickManager = plugin.getTickManager();
        if (tickManager != null && entity.hasStoredContents()) {
            tickManager.markActive(world, entity.getPosKey(), TickManager.BlockType.COOKING_POT);
        }
        CookingPotBlockBehavior behavior = CookingPotBlockBehavior.getBlockBehavior(cookingPotLocation);
        if (behavior != null) {
            entity.setHasHeatSource(behavior.checkHeatSource(entity.getPos(), world));
        }
    }

    private void debug(Supplier<String> messageSupplier) {
        if (plugin.isDebugEnabled(DebugCategory.COOKING_POT)) {
            plugin.getLogger().info(I18n.formatConsole("debug.cooking_pot_fill", "message", messageSupplier.get()));
        }
    }

    private String summarizePot(CookingPotBlockEntity entity) {
        if (entity == null) {
            return "null";
        }
        List<String> parts = new ArrayList<>();
        for (int slot : entity.getLayout().inputSlots()) {
            ItemStack item = entity.getInventorySlot(slot);
            if (item != null && !item.getType().isAir()) {
                parts.add("i" + slot + "=" + summarizeItem(item));
            }
        }
        for (int slot : entity.getLayout().containerSlots()) {
            ItemStack item = entity.getInventorySlot(slot);
            if (item != null && !item.getType().isAir()) {
                parts.add("c" + slot + "=" + summarizeItem(item));
            }
        }
        for (int slot : entity.getLayout().pendingOutputSlots()) {
            ItemStack item = entity.getInventorySlot(slot);
            if (item != null && !item.getType().isAir()) {
                parts.add("p" + slot + "=" + summarizeItem(item));
            }
        }
        for (int slot : entity.getLayout().outputSlots()) {
            ItemStack item = entity.getInventorySlot(slot);
            if (item != null && !item.getType().isAir()) {
                parts.add("o" + slot + "=" + summarizeItem(item));
            }
        }
        return parts.isEmpty() ? "empty" : String.join(",", parts);
    }

    private String summarizeItem(ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return "empty";
        }
        String customId = ItemUtils.getCustomItemId(item);
        String id = customId != null ? customId : item.getType().name();
        return id + "x" + item.getAmount();
    }

    private Component ingredientLabel(RecipeIngredient ingredient) {
        var separator = JoinConfiguration.separator(Component.text(" / "));
        if (ingredient instanceof RecipeIngredient.Tag tag) {
            var examples = RecipeIngredientIcons.resolveTagIngredientOptionsPreview(tag, 2);
            if (examples.isEmpty()) return Component.text("#" + tag.key());
            Component label = Component.join(separator, examples.stream()
                    .map(ItemUtils::getTranslatableDisplayComponent).toList());
            return RecipeIngredientIcons.resolveTagIngredientOptionsSize(tag) > 2
                    ? label.append(Component.text("…")) : label;
        }
        if (ingredient instanceof RecipeIngredient.Item item) {
            var icon = item.createStack();
            return icon == null || icon.isEmpty() ? Component.text(item.key().toString())
                    : ItemUtils.getTranslatableDisplayComponent(icon);
        }
        return Component.join(separator, ((RecipeIngredient.Choice) ingredient).options().stream().limit(2)
                .map(this::ingredientLabel).toList());
    }

    private FillResult unavailable(Player player) {
        return notice(player, I18n.getComponent("gui.recipe.pot_unavailable", player));
    }

    private FillResult notice(Player player, Component message) {
        player.sendActionBar(message);
        return new FillResult(false, FillButtonState.CHECK, message);
    }

    enum FillButtonState {
        CHECK("fill", "gui.recipe.fill_check"),
        READY("fill", "gui.recipe.fill_ready"),
        FILLED("fill-success", "gui.recipe.ingredients_filled"),
        INVENTORY_FULL("fill-inventory-full", "gui.recipe.inventory_full"),
        MISSING_INGREDIENTS("fill-missing", "gui.recipe.missing_ingredients");

        private final String itemKey;
        private final String messageKey;

        FillButtonState(String itemKey, String messageKey) {
            this.itemKey = itemKey;
            this.messageKey = messageKey;
        }

        String itemKey() {
            return itemKey;
        }

        Map<String, String> placeholders(Player player) {
            return Map.of("status", I18n.get(messageKey, player));
        }
    }

    record FillResult(boolean returnToPot, FillButtonState buttonState, Component notice) {}
}
