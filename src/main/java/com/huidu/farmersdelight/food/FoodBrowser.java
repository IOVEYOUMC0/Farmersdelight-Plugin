package com.huidu.farmersdelight.food;

import com.huidu.farmersdelight.api.food.FoodRegistry;
import com.huidu.farmersdelight.api.item.FarmersDelightItems;
import com.huidu.farmersdelight.gui.GuiPaging;
import com.huidu.farmersdelight.gui.RecipeAccess;
import com.huidu.farmersdelight.gui.RecipeViewGui;
import com.huidu.farmersdelight.gui.recipebook.RecipeBookGui;
import com.huidu.farmersdelight.statistics.TasteHistory;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import static com.huidu.farmersdelight.food.FoodInformationService.*;
import static com.huidu.farmersdelight.food.FoodMenu.*;

final class FoodBrowser {
    private static final int SIZE = 36;
    private final FoodInformationService service;
    private final FoodDetails details;

    FoodBrowser(FoodInformationService service) {
        this.service = service;
        this.details = new FoodDetails(service);
    }

    private Consumer<Player> back(Player player) {
        return player.hasPermission("farmersdelight.command.recipe")
                ? p -> {
                    if (p.hasPermission("farmersdelight.command.recipe")) new RecipeViewGui(service.plugin, p).open(p);
                    else p.closeInventory();
                } : null;
    }

    void held(Player player, ItemStack item) {
        details.open(player, FarmersDelightItems.idOf(item), INFO, null, 0);
    }

    void list(Player player, CollectionView query, boolean fromEffects) {
        String permission = fromEffects ? EFFECTS : COLLECTION;
        if (!service.access(player, permission)) return;
        FoodIndex index = service.index();
        if (index == null) return;
        if (query.filter().equals("effect") && !index.data().effects().containsKey(query.value())) {
            if (fromEffects) effects(player, null, 0);
            else list(player, CollectionView.ALL, false);
            return;
        }
        var history = service.history(player);
        var locked = service.options().locked();
        var rows = query.rows(index, history, locked, food -> service.visible(player, food));
        int pages = GuiPaging.pageCount(rows.size(), SIZE);
        int page = GuiPaging.clampPage(query.page(), pages);
        CollectionView selected = query.page(page);
        if (!fromEffects) service.remember(player, selected);
        Consumer<Player> draw = p -> list(p, selected, fromEffects);
        var title = text(player, fromEffects ? "providers" : "title");
        FoodMenu menu = new FoodMenu(index, permission, GuiPaging.withPageInfo(title, page + 1, pages), draw);
        var previous = fromEffects ? (Consumer<Player>) p -> effects(p, null, 0) : back(player);
        menu.pager(player, page, pages, (p, number) -> list(p, query.page(number), fromEffects), previous);
        if (query.filter().equals("effect")) {
            menu.set(4, FoodLore.effectIcon(index, player, query.value()), null);
        } else if (history.state() == TasteHistory.State.READY) {
            var progress = service.summarize(player, index, history);
            var counts = progress.namespaces().get(query.filter().equals("addon") ? query.value() : "");
            if (counts != null) menu.button(4, Material.CAKE,
                    field(player, "progress", counts.eaten() + "/" + counts.total() + " (" + counts.percent() + "%)"), null);
        }
        if (!fromEffects) controls(player, menu, selected, history, draw);
        if (rows.isEmpty()) {
            String reason = switch (history.state()) {
                case UNAVAILABLE -> "unavailable";
                case NOT_LOADED, LOADING -> "loading";
                default -> "empty";
            };
            menu.button(22, Material.PAPER, text(player, reason), draw);
        }
        int start = GuiPaging.startIndex(page, SIZE);
        for (int i = start; i < Math.min(rows.size(), start + SIZE); i++) {
            var food = index.data().foods().get(rows.get(i));
            int slot = i - start + 9;
            boolean visible = service.visible(player, food);
            if (!visible && locked == FoodOptions.Locked.UNKNOWN) {
                menu.button(slot, Material.GRAY_DYE, text(player, "unknown"), null);
                continue;
            }
            var stack = FoodLore.icon(index, player, food.displayItemId(), food);
            if (food.displayName() != null) RecipeBookGui.rename(stack, Component.text(food.displayName()));
            var lore = FoodLore.lines(index, player, food, history);
            if (visible && !food.recipes().isEmpty()) lore.add(text(player, "view"));
            if (!visible && locked == FoodOptions.Locked.FULL) lore.add(text(player, "locked_recipe"));
            lore.add(text(player, "details"));
            RecipeBookGui.applyLore(stack, lore);
            menu.set(slot, stack, (p, right) -> {
                if (!right && visible) {
                    for (var target : food.recipes()) {
                        if (RecipeAccess.open(p, target, () -> draw.accept(p))) return;
                    }
                }
                details.open(p, food.id(), permission, draw, 0);
            });
        }
        service.show(player, menu, history);
    }

    private void controls(Player player, FoodMenu menu, CollectionView selected, TasteHistory.Snapshot history,
                          Consumer<Player> draw) {
        boolean track = history.state() != TasteHistory.State.DISABLED;
        menu.button(0, Material.BOOK, text(player, "all"), p -> list(p, CollectionView.ALL, false));
        if (track) {
            menu.button(1, Material.LIME_DYE, text(player, "eaten"), p -> service.collection(p, "eaten"));
            menu.button(2, Material.GRAY_DYE, text(player, "uneaten"), p -> service.collection(p, "uneaten"));
        }
        menu.button(6, Material.CHEST, text(player, "categories"), p -> choose(p, "category", 0, draw));
        menu.button(7, Material.WRITABLE_BOOK, text(player, "addons"), p -> choose(p, "addon", 0, draw));
        menu.button(8, Material.POTION, text(player, "effects"), p -> choose(p, "effect", 0, draw));
        menu.button(46, Material.COMPASS, field(player, "filter", selected.value().isEmpty()
                ? text(player, selected.filter()) : Component.text(selected.value())), null);
        menu.button(47, Material.HOPPER, field(player, "sort", text(player, "sort_" +
                selected.sort().name().toLowerCase(Locale.ROOT))), p -> list(p, selected.nextSort(track), false));
        menu.button(51, Material.SPYGLASS, text(player, "search"), p -> {
            p.closeInventory();
            p.sendMessage(text(p, "search_prompt").clickEvent(ClickEvent.suggestCommand("/fd collection search ")));
        });
        if (track) menu.button(52, Material.CLOCK, text(player, switch (history.state()) {
            case UNAVAILABLE -> "unavailable";
            case READY -> "refresh";
            default -> "loading";
        }), p -> {
            if (history.state() == TasteHistory.State.UNAVAILABLE) TasteHistory.load(p.getUniqueId());
            draw.accept(p);
        });
    }

    private void choose(Player player, String mode, int number, Consumer<Player> back) {
        FoodIndex index = service.index();
        if (index == null || !service.access(player, COLLECTION)) return;
        var ids = switch (mode) {
            case "category" -> index.categories();
            case "addon" -> index.namespaces();
            default -> List.copyOf(index.data().byEffect().keySet());
        };
        int pages = GuiPaging.pageCount(ids.size(), SIZE);
        int page = GuiPaging.clampPage(number, pages);
        var menu = new FoodMenu(index, COLLECTION, GuiPaging.withPageInfo(text(player, "select"), page + 1, pages),
                p -> choose(p, mode, page, back));
        menu.pager(player, page, pages, (p, next) -> choose(p, mode, next, back), back);
        int start = GuiPaging.startIndex(page, SIZE);
        if (ids.isEmpty()) menu.button(22, Material.PAPER, text(player, "empty"), null);
        for (int i = start; i < Math.min(ids.size(), start + SIZE); i++) {
            String id = ids.get(i);
            int slot = i - start + 9;
            if (mode.equals("effect")) menu.set(slot, FoodLore.effectIcon(index, player, id),
                    (p, right) -> service.collection(p, mode, id));
            else menu.button(slot, Material.BOOK, mode.equals("category") ? FoodLore.category(index, player, id)
                    : Component.text(id), p -> service.collection(p, mode, id));
        }
        service.show(player, menu);
    }

    void effects(Player player, FoodRegistry.Kind filter, int number) {
        FoodIndex index = service.index();
        if (index == null || !service.access(player, EFFECTS)) return;
        var values = index.data().effects().values().stream().filter(effect -> filter == null || effect.kind() == filter).toList();
        int pages = GuiPaging.pageCount(values.size(), SIZE);
        int page = GuiPaging.clampPage(number, pages);
        var menu = new FoodMenu(index, EFFECTS, GuiPaging.withPageInfo(text(player, "effect_title"), page + 1, pages),
                p -> effects(p, filter, page));
        menu.pager(player, page, pages, (p, next) -> effects(p, filter, next), back(player));
        menu.button(2, Material.BOOK, text(player, "all"), p -> effects(p, null, 0));
        for (var kind : FoodRegistry.Kind.values()) {
            menu.button(3 + kind.ordinal(), FoodLore.material(kind), FoodLore.kind(player, kind),
                    p -> effects(p, kind, 0));
        }
        int start = GuiPaging.startIndex(page, SIZE);
        if (values.isEmpty()) menu.button(22, Material.PAPER, text(player, "empty"), null);
        for (int i = start; i < Math.min(values.size(), start + SIZE); i++) {
            String id = values.get(i).id();
            menu.set(9 + i - start, FoodLore.effectIcon(index, player, id), (p, right) -> service.effects(p, id));
        }
        service.show(player, menu);
    }
}
