package com.huidu.farmersdelight.compat;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.FarmersDelightApi;
import com.huidu.farmersdelight.api.buff.BuffDisplaySettings;
import com.huidu.farmersdelight.api.buff.CustomBuff;
import com.huidu.farmersdelight.api.buff.CustomBuffRegistry;
import com.huidu.farmersdelight.api.recipe.FarmersDelightRecipeDiscovery;
import com.huidu.farmersdelight.api.text.FarmersDelightText;
import com.huidu.farmersdelight.manager.BuffBossbarManager;
import me.clip.placeholderapi.PlaceholderAPI;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Optional;

public final class PlaceholderApiHook extends PlaceholderExpansion {

    private final FarmersDelightPlugin plugin;

    public PlaceholderApiHook(FarmersDelightPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public @NotNull String getIdentifier() {
        return "farmersdelight";
    }

    @Override
    @SuppressWarnings("UnstableApiUsage")
    public @NotNull String getAuthor() {
        return String.join(", ", plugin.getPluginMeta().getAuthors());
    }

    @Override
    @SuppressWarnings("UnstableApiUsage")
    public @NotNull String getVersion() {
        return plugin.getPluginMeta().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    /** Stops PAPI callbacks once the plugin is disabled; a disabled plugin must not keep its classloader alive. */
    public void unregisterExpansion() {
        try {
            PlaceholderAPI.unregisterExpansion(this);
        } catch (RuntimeException | LinkageError ignored) {
            // The expansion is already gone (PAPI disabled, reload race); nothing left to release.
        }
    }

    @Override
    public @Nullable String onRequest(@Nullable OfflinePlayer offline, @NotNull String params) {
        if (params == null || params.isEmpty()) {
            return "";
        }
        String key = params.toLowerCase(Locale.ROOT);
        if ("buff_count".equals(key)) {
            return Integer.toString(activeBuffCount(offline));
        }
        if ("api_version".equals(key)) {
            return Integer.toString(FarmersDelightApi.get().apiVersion());
        }
        if ("discovery_enabled".equals(key)) {
            return FarmersDelightRecipeDiscovery.isEnabled() ? "1" : "0";
        }
        if ("discovered_cooking_pot".equals(key)) {
            return Integer.toString(discovered(offline, FarmersDelightRecipeDiscovery.TYPE_COOKING_POT));
        }
        if ("discovered_cutting_board".equals(key)) {
            return Integer.toString(discovered(offline, FarmersDelightRecipeDiscovery.TYPE_CUTTING_BOARD));
        }
        if ("discovered_total".equals(key)) {
            return Integer.toString(discovered(offline, FarmersDelightRecipeDiscovery.TYPE_COOKING_POT)
                    + discovered(offline, FarmersDelightRecipeDiscovery.TYPE_CUTTING_BOARD));
        }
        if (key.startsWith("buff_")) {
            return resolveBuff(offline, key.substring("buff_".length()));
        }
        return null;
    }

    private static int discovered(@Nullable OfflinePlayer offline, String typeId) {
        return onlinePlayer(offline)
                .map(player -> FarmersDelightRecipeDiscovery.unlockedOf(player, typeId).size())
                .orElse(0);
    }

    private int activeBuffCount(@Nullable OfflinePlayer offline) {
        return onlinePlayer(offline)
                .map(player -> {
                    int count = 0;
                    for (CustomBuff buff : CustomBuffRegistry.all()) {
                        try {
                            if (buff.isActive(player)) count++;
                        } catch (RuntimeException ignored) {
                        }
                    }
                    return count;
                })
                .orElse(0);
    }

    private String resolveBuff(@Nullable OfflinePlayer offline, String rest) {
        int lastUnderscore = rest.lastIndexOf('_');
        if (lastUnderscore <= 0) return "";

        // Longest fields must be checked first because their names contain underscores.
        String idPart;
        String field;
        String[] compoundFields = {
                "show_duration", "show_amplifier", "time_fmt", "priority", "category", "visible", "icon", "active",
                "level", "time", "name"
        };
        field = null;
        idPart = null;
        for (String candidate : compoundFields) {
            String suffix = "_" + candidate;
            if (rest.endsWith(suffix) && rest.length() > suffix.length()) {
                field = candidate;
                idPart = rest.substring(0, rest.length() - suffix.length());
                break;
            }
        }
        if (field == null || idPart == null || idPart.isEmpty()) return "";

        // <ns>_<id> -> <ns>:<id>. Use the FIRST underscore as the namespace separator since custom buff
        // paths can themselves contain underscores (e.g. brewinandchewin:sweet_heart).
        int firstUnderscore = idPart.indexOf('_');
        if (firstUnderscore <= 0) return "";
        String buffId = idPart.substring(0, firstUnderscore) + ":" + idPart.substring(firstUnderscore + 1);
        String selectedField = field;

        CustomBuff buff = findById(buffId);
        if (buff == null) return "";
        BuffDisplaySettings display = displaySettings(buff);

        return onlinePlayer(offline)
                .map(player -> switch (selectedField) {
                    case "active" -> buff.isActive(player) ? "1" : "0";
                    case "level" -> Integer.toString(buff.level(player));
                    case "time" -> Integer.toString(buff.remainingSeconds(player));
                    case "time_fmt" -> FarmersDelightText.formatDuration(buff.remainingSeconds(player));
                    case "name" -> resolveName(buff);
                    case "icon" -> display.icon();
                    case "priority" -> Integer.toString(display.priority());
                    case "category" -> display.category();
                    case "show_duration" -> display.showDuration() ? "1" : "0";
                    case "show_amplifier" -> display.showAmplifier() ? "1" : "0";
                    case "visible" -> display.visible() ? "1" : "0";
                    default -> "";
                })
                .orElseGet(() -> inactiveDefault(selectedField, buff, display));
    }

    private static String inactiveDefault(String field, CustomBuff buff, BuffDisplaySettings display) {
        return switch (field) {
            case "active", "level", "time" -> "0";
            case "time_fmt" -> "0:00";
            case "name" -> resolveName(buff);
            case "icon" -> display.icon();
            case "priority" -> Integer.toString(display.priority());
            case "category" -> display.category();
            case "show_duration" -> display.showDuration() ? "1" : "0";
            case "show_amplifier" -> display.showAmplifier() ? "1" : "0";
            case "visible" -> display.visible() ? "1" : "0";
            default -> "";
        };
    }

    private static BuffDisplaySettings displaySettings(CustomBuff buff) {
        BuffBossbarManager manager = BuffBossbarManager.active();
        if (manager != null) return manager.displaySettings(buff);
        try {
            BuffDisplaySettings settings = buff.display();
            return settings == null ? BuffDisplaySettings.DEFAULT : settings;
        } catch (RuntimeException | LinkageError ignored) {
            return BuffDisplaySettings.DEFAULT;
        }
    }

    private static String resolveName(CustomBuff buff) {
        String key = buff.nameKey();
        if (key == null || key.isEmpty()) return buff.id();
        return FarmersDelightText.serverText(key);
    }

    private static CustomBuff findById(String id) {
        return CustomBuffRegistry.byId(id);
    }

    private static Optional<Player> onlinePlayer(@Nullable OfflinePlayer offline) {
        if (offline == null) return Optional.empty();
        if (offline instanceof Player p && p.isOnline()) return Optional.of(p);
        Player p = Bukkit.getPlayer(offline.getUniqueId());
        return (p != null && p.isOnline()) ? Optional.of(p) : Optional.empty();
    }
}
