package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.config.RecipeModules;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;

/** Player-owned lists of recipe IDs. Only resolve them against the current visible recipes. */
public final class RecipeBookmarks {
    public enum View { ALL, FAVORITES, RECENT }
    private final NamespacedKey favorites;
    private final NamespacedKey recent;

    public RecipeBookmarks(boolean pot) {
        String station = pot ? "pot" : "board";
        favorites = new NamespacedKey("farmersdelight", station + "_favorites");
        recent = new NamespacedKey("farmersdelight", station + "_recent");
    }

    public List<String> read(Player player, View view) {
        if (view == View.ALL || !RecipeModules.current().favorites()) return List.of();
        return stored(player, view);
    }

    private List<String> stored(Player player, View view) {
        return player.getPersistentDataContainer().getOrDefault(
                view == View.RECENT ? recent : favorites, PersistentDataType.LIST.strings(), List.of());
    }

    public boolean toggle(Player player, String id) {
        if (!RecipeModules.current().favorites()) return false;
        List<String> updated = new ArrayList<>(stored(player, View.FAVORITES));
        if (!updated.remove(id)) {
            if (updated.size() >= 64) return false;
            updated.addFirst(id);
        }
        player.getPersistentDataContainer().set(favorites, PersistentDataType.LIST.strings(), updated);
        return true;
    }

    public int favoriteCount(Player player) {
        return read(player, View.FAVORITES).size();
    }

    public List<String> favoriteSnapshot(Player player) {
        return List.copyOf(read(player, View.FAVORITES));
    }

    public boolean clearFavorites(Player player) {
        return clearFavorites(player, null);
    }

    /** Compare and remove on the player's owning thread without yielding between the two operations. */
    public boolean clearFavorites(Player player, List<String> expected) {
        if (!RecipeModules.current().favorites()) return false;
        List<String> current = stored(player, View.FAVORITES);
        if (current.isEmpty() || (expected != null && !expected.equals(current))) return false;
        player.getPersistentDataContainer().remove(favorites);
        return true;
    }

    public void remember(Player player, String id) {
        if (!RecipeModules.current().favorites()) return;
        List<String> previous = stored(player, View.RECENT);
        if (!previous.isEmpty() && previous.getFirst().equals(id)) return;
        player.getPersistentDataContainer().set(recent, PersistentDataType.LIST.strings(), prepend(previous, id));
    }

    public static List<String> prepend(List<String> previous, String id) {
        List<String> updated = new ArrayList<>();
        updated.add(id);
        for (String entry : previous) {
            if (!id.equals(entry)) updated.add(entry);
            if (updated.size() == 12) break;
        }
        return updated;
    }
}
