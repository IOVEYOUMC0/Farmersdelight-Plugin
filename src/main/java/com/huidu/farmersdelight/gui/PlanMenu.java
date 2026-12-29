package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.api.recipe.JumpTarget;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.util.ItemUtils;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** One physical chest and one calculation per viewer. No shared mutable lore or callable inventory items. */
final class PlanMenu implements InventoryHolder {
    private static final int PAGE = 36;
    private static final int[] PRESETS = {1, 8, 16, 32, 64};
    private final RecipePlanning service;
    private final Session session;
    private final PlanningGoal goal;
    private final boolean planner;
    private final boolean subtract;
    final PlanningSettings settings;
    private final Inventory inventory;
    private final Map<Integer, PlanCapture.Preview> actions = new HashMap<>();
    private PlanCapture.Snapshot capture;
    private PlanCalculator.Result result;
    private int page;
    private int pages;
    private boolean failed;
    private volatile boolean retired;

    // A dispatch refusal does not prove the viewer closed the inventory. Keep click protection until close.
    void retire() { retired = true; }

    record Session(UUID owner, long revision, PlanningSettings settings) {
        boolean accepts(UUID viewer, Object expectedMenu, Object openMenu, long currentRevision,
                        PlanningSettings currentSettings) {
            return owner.equals(viewer) && expectedMenu == openMenu
                    && revision == currentRevision && settings == currentSettings;
        }
    }

    PlanMenu(RecipePlanning service, Player player, PlanningGoal goal, boolean planner, boolean subtract,
             PlanningSettings settings, long revision) {
        this.service = service;
        session = new Session(player.getUniqueId(), revision, settings);
        this.goal = goal;
        this.planner = planner;
        this.subtract = subtract;
        this.settings = settings;
        inventory = Bukkit.createInventory(this, 54, I18n.getComponent(
                planner ? "planning.title" : "planning.tracking_title", player));
    }

    @Override public @NotNull Inventory getInventory() { return inventory; }

    void open(Player player) {
        button(22, Material.CLOCK, I18n.getComponent("planning.loading", player));
        player.openInventory(inventory);
    }

    boolean current(Player player) {
        return session.owner.equals(player.getUniqueId()) && player.getOpenInventory().getTopInventory().getHolder(false) == this;
    }

    boolean valid(Player player) {
        return !retired && session.accepts(player.getUniqueId(), this,
                player.getOpenInventory().getTopInventory().getHolder(false), service.revision(), service.settings())
                && (planner ? service.canPlan(player) : service.viewingTrack(player, goal))
                && (!goal.custom() || service.canPlan(player))
                && RecipeAccess.canView(player, goal.target()) && (capture == null || capture.permitted(player));
    }

    void failed(Player player, boolean complex) {
        failed = true;
        inventory.clear();
        button(22, Material.BARRIER, I18n.getComponent(complex ? "planning.limit" : "planning.unsupported", player));
        button(46, Material.BOOK, I18n.getComponent("planning.view", player));
        if (complex && planner) button(48, Material.PAPER, I18n.getComponent("planning.direct", player));
        if (complex) button(52, Material.CLOCK, I18n.getComponent("planning.refresh", player));
        if (!planner) button(51, Material.RED_DYE, I18n.getComponent("planning.stop", player));
    }

    void draw(Player player, PlanCapture.Snapshot data, PlanCalculator.Result answer, int requestedPage) {
        capture = data;
        result = answer;
        var extras = List.copyOf(answer.leftovers().entrySet());
        int size = result.lines().size() + extras.size();
        pages = GuiPaging.pageCount(size, PAGE);
        page = GuiPaging.clampPage(requestedPage, pages);
        inventory.clear();
        actions.clear();
        int start = GuiPaging.startIndex(page, PAGE);
        for (int slot = 0; slot < PAGE && start + slot < size; slot++) {
            int position = start + slot;
            if (position < result.lines().size()) drawLine(player, slot, result.lines().get(position));
            else {
                var extra = extras.get(position - result.lines().size());
                var item = data.products().get(extra.getKey());
                preview(player, slot, item, List.of(
                        I18n.getComponent("planning.surplus", player, Map.of("amount", Integer.toString(extra.getValue())))));
            }
        }
        if (page > 0) button(45, Material.ARROW, I18n.getComponent("planning.previous", player));
        if (page + 1 < pages) button(53, Material.ARROW, I18n.getComponent("planning.next", player));
        button(46, Material.BOOK, I18n.getComponent("planning.view", player));
        button(52, Material.CLOCK, I18n.getComponent("planning.refresh", player));
        if (planner) {
            for (int i = 0; i < PRESETS.length; i++) {
                if (PRESETS[i] > settings.maxAmount()) continue;
                ItemStack icon = new ItemStack(PRESETS[i] == goal.amount() ? Material.GOLD_INGOT : Material.PAPER, PRESETS[i]);
                put(38 + i, icon, I18n.getComponent("planning.amount", player,
                        Map.of("amount", Integer.toString(PRESETS[i]))), List.of());
            }
            if (goal.amount() > 1) button(37, Material.RED_DYE, I18n.getComponent("planning.less", player));
            if (goal.amount() < settings.maxAmount()) button(43, Material.LIME_DYE, I18n.getComponent("planning.more", player));
            button(48, Material.CRAFTING_TABLE, I18n.getComponent(goal.custom() ?
                    "planning.direct" : "planning.expand", player));
            button(50, Material.CHEST, I18n.getComponent(subtract ?
                    "planning.ignore_inventory" : "planning.deduct_inventory", player));
            if (service.canTrack(player)) button(51, Material.COMPASS, I18n.getComponent("planning.start", player));
        } else {
            if (service.canPlan(player)) button(48, Material.CRAFTING_TABLE, I18n.getComponent("planning.title", player));
            button(51, Material.RED_DYE, I18n.getComponent("planning.stop", player));
        }
        List<Component> lore = new ArrayList<>();
        lore.add(I18n.getComponent("planning.summary", player, Map.of("amount", Integer.toString(goal.amount()),
                "have", Integer.toString(answer.allocated()), "need", Integer.toString(answer.needed()))));
        lore.add(station(player, goal.target(), answer.batches()));
        lore.add(I18n.getComponent("planning.page", player, Map.of("page", Integer.toString(page + 1),
                "pages", Integer.toString(pages))));
        if (data.limited()) lore.add(I18n.getComponent("planning.partial", player));
        if (answer.estimate()) lore.add(I18n.getComponent("planning.approximate", player));
        preview(player, 49, data.result(), lore);
    }

    private void drawLine(Player player, int slot, PlanCalculator.Line line) {
        var preview = capture.previews().get(line.index());
        var display = preview.display();
        List<Component> lore = new ArrayList<>();
        lore.add(I18n.getComponent(switch (preview.role()) {
            case TOOL -> "planning.tool";
            case CONTAINER -> "planning.container";
            case MATERIAL -> "planning.material";
        }, player));
        if (line.needed() > 0) {
            lore.add(I18n.getComponent("planning.count", player, Map.of("have", Integer.toString(line.allocated()),
                    "need", Integer.toString(line.needed()), "missing", Integer.toString(line.needed() - line.allocated()))));
        }
        if (line.uses() > 0) lore.add(I18n.getComponent("planning.uses", player,
                Map.of("uses", Integer.toString(line.uses()))));
        if (!preview.label().isEmpty()) lore.add(Component.text(preview.label(), NamedTextColor.GRAY));
        else lore.add(I18n.getComponent("planning.choice", player));
        if (line.blocked() || preview.unavailable()) lore.add(I18n.getComponent("planning.blocked", player));
        if (line.expanded() && preview.selected() >= 0) {
            var option = preview.routes().get(preview.selected());
            lore.add(station(player, option.target(), line.batches()));
            lore.add(Component.text(option.target().recipeId(), NamedTextColor.GRAY));
        }
        if (planner && !preview.routes().isEmpty()) {
            actions.put(slot, preview);
            lore.add(I18n.getComponent(preview.selected() >= 0 ? "planning.collapse_one" : "planning.expand_one", player));
            if (preview.routes().size() > 1) lore.add(I18n.getComponent("planning.alternate", player,
                    Map.of("routes", Integer.toString(preview.routes().size()))));
        } else if (planner && preview.role() == PlanCalculator.Role.MATERIAL) {
            lore.add(I18n.getComponent("planning.base", player));
        }
        preview(player, slot, display, lore);
    }

    private void preview(Player player, int slot, ItemStack source, List<Component> lore) {
        ItemStack icon = service.foodInformation().preview(player, source, Material.PAPER);
        Component display = icon.getItemMeta().displayName();
        Component name = source == null ? I18n.getComponent("planning.unknown", player)
                : display != null ? display : ItemUtils.getDisplayComponent(icon, player);
        put(slot, icon, name, lore);
    }

    private static Component station(Player player, JumpTarget target, int batches) {
        return I18n.getComponent("planning.station", player, Map.of("times", Integer.toString(batches)))
                .append(Component.text(target.typeId(), NamedTextColor.YELLOW));
    }

    private void button(int slot, Material icon, Component name) {
        put(slot, new ItemStack(icon), name, List.of());
    }

    private void put(int slot, ItemStack stack, Component name, List<Component> lines) {
        stack.setAmount(Math.clamp(stack.getAmount(), 1, stack.getMaxStackSize()));
        stack.editMeta(meta -> {
            meta.displayName(name.decoration(TextDecoration.ITALIC, false));
            List<Component> lore = new ArrayList<>(lines);
            var original = meta.lore();
            if (original != null) lore.addAll(original);
            meta.lore(lore);
        });
        inventory.setItem(slot, stack);
    }

    void click(Player player, int slot, ClickType click) {
        if ((click != ClickType.LEFT && click != ClickType.RIGHT) || slot < 0 || slot >= inventory.getSize()
                || inventory.getItem(slot) == null || (result == null && !failed)) return;
        if (slot == 46 || slot == 49) {
            if (!RecipeAccess.open(player, goal.target(), null)) {
                player.closeInventory();
                player.sendMessage(I18n.getComponent("links.unavailable", player));
            }
        } else if (slot == 51) {
            player.closeInventory();
            service.changeTracking(player, goal, !planner);
        } else if (slot == 48) {
            PlanningGoal next = !planner ? goal : new PlanningGoal(goal.target(), goal.amount(),
                    !failed && !goal.custom(), Map.of());
            service.openMenu(player, next, true, subtract, 0);
        } else if (slot == 52) {
            refresh(player);
        } else if (result != null) {
            if (slot == 45 || slot == 53) draw(player, capture, result, page + (slot == 45 ? -1 : 1));
            else if (planner) edit(player, slot, click);
        }
    }

    void refresh(Player player) {
        service.openMenu(player, goal, planner, subtract, page);
    }

    private void edit(Player player, int slot, ClickType click) {
        if (slot == 50) service.openMenu(player, goal, true, !subtract, page);
        else if (slot >= 37 && slot <= 43) {
            int amount = switch (slot) {
                case 37 -> goal.amount() - 1;
                case 43 -> goal.amount() + 1;
                default -> PRESETS[slot - 38];
            };
            if (amount > 0 && amount <= settings.maxAmount()) {
                service.openMenu(player, goal.amount(amount), true, subtract, page);
            }
        } else if (actions.containsKey(slot)) {
            var row = actions.get(slot);
            var selection = click == ClickType.LEFT && row.selected() >= 0 ? PlanningGoal.Choice.CLOSED
                    : row.routes().get((row.selected() + 1) % row.routes().size());
            var next = goal.choose(row.id(), selection);
            if (next == null) player.sendMessage(I18n.getComponent("planning.limit", player));
            else service.openMenu(player, next, true, subtract, page);
        }
    }
}
