package com.huidu.farmersdelight.gui;

import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;

/** Player-owned lists of recipe IDs. Only resolve them against the current visible recipes. */
final class RecipeBookmarks {
    enum View { ALL, FAVORITES, RECENT }
    private final NamespacedKey favorites;
    private final NamespacedKey recent;

    RecipeBookmarks(boolean pot) {
        String station = pot ? "pot" : "board";
        favorites = new NamespacedKey("farmersdelight", station + "_favorites");
        recent = new NamespacedKey("farmersdelight", station + "_recent");
    }

    List<String> read(Player player, View view) {
        if (view == View.ALL) return List.of();
        return player.getPersistentDataContainer().getOrDefault(
                view == View.RECENT ? recent : favorites, PersistentDataType.LIST.strings(), List.of());
    }

    boolean toggle(Player player, String id) {
        List<String> updated = new ArrayList<>(read(player, View.FAVORITES));
        if (!updated.remove(id)) {
            if (updated.size() >= 64) return false;
            updated.addFirst(id);
        }
        player.getPersistentDataContainer().set(favorites, PersistentDataType.LIST.strings(), updated);
        return true;
    }

    void remember(Player player, String id) {
        List<String> previous = read(player, View.RECENT);
        if (!previous.isEmpty() && previous.getFirst().equals(id)) return;
        player.getPersistentDataContainer().set(recent, PersistentDataType.LIST.strings(), prepend(previous, id));
    }

    static List<String> prepend(List<String> previous, String id) {
        List<String> updated = new ArrayList<>();
        updated.add(id);
        for (String entry : previous) {
            if (!id.equals(entry)) updated.add(entry);
            if (updated.size() == 12) break;
        }
        return updated;
    }
}
