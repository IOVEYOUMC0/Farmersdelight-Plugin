package com.huidu.farmersdelight.resource;

import com.google.gson.stream.JsonReader;
import com.huidu.farmersdelight.api.config.ConfigFileUpdater;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.util.compat.CraftEngineAdapter;
import com.huidu.farmersdelight.util.yaml.BukkitYamlValueWriter;
import com.huidu.farmersdelight.util.yaml.YamlFileTransaction;
import net.momirealms.craftengine.core.plugin.config.Config;
import net.momirealms.craftengine.core.plugin.config.ConfigValue;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.regex.Pattern;

/** Select a default only for a newly installed sign subpack. */
final class CanvasSignPack {
    private static final List<String> SWITCH = List.of("subpacks", "canvas_signs");
    private static final String KEY = "subpacks.canvas_signs";
    private static final int SIGN_STATES = 17 * (16 + 4 + 16 * 2 + 4) * 2;
    private static final int BASE_STATES = 649;
    // Only live CE state keys can reuse a cached slot. Retired colors and properties still cost a slot.
    private static final Pattern SIGN = Pattern.compile(
            "farmersdelight:(?:(?:white|orange|magenta|light_blue|yellow|lime|pink|gray|light_gray|"
                    + "cyan|purple|blue|brown|green|red|black)_)?"
                    + "(?:(?:canvas_wall_sign|wall_hanging_canvas_sign)\\[facing=(?:north|south|east|west)"
                    + "|(?:canvas_sign\\[|hanging_canvas_sign\\[attached=(?:true|false),)rotation=(?:[0-9]|1[0-5]))"
                    + ",waterlogged=(?:true|false)\\]");

    private CanvasSignPack() {}

    static int initialize(Path root) {
        try {
            return initialize(root.resolve("pack.yml"), CraftEngineAdapter::supportsCanvasSigns, Config::serverSideBlocks,
                    root.getParent().getParent().resolve("cache/custom_block_states.json"));
        } catch (IOException | RuntimeException | LinkageError failure) {
            I18n.logWarning("plugin.canvas_sign_init_failed", "error", failure.toString());
            return 0;
        }
    }

    static int initialize(Path pack, BooleanSupplier support, IntSupplier blockLimit, Path cache) throws IOException {
        YamlConfiguration meta;
        try {
            meta = ConfigFileUpdater.readYamlFile(pack);
        } catch (InvalidConfigurationException broken) {
            throw new IOException("Invalid " + pack, broken);
        }
        if (meta.isSet(KEY) || !ConfigValue.of("enable", meta.get("enable", true)).getAsBoolean()) return 0;
        boolean supported = support.getAsBoolean();
        int capacity = supported ? blockLimit.getAsInt() : 0;
        int required = supported ? requiredStates(cache) : 0;
        boolean activate = supported && capacity >= required;
        List<YamlFileTransaction.Edit> edits = List.of(new YamlFileTransaction.SetValue(SWITCH, activate));
        var outcome = YamlFileTransaction.apply(pack, edits, BukkitYamlValueWriter.INSTANCE,
                BukkitYamlValueWriter.check(edits));
        if (!outcome.written()) throw new IOException(pack + ": " + outcome.reason());
        if (!supported) I18n.logWarning("plugin.canvas_sign_unsupported");
        else if (!activate) I18n.logWarning("plugin.canvas_sign_capacity", "required", required, "capacity", capacity);
        return 1;
    }

    // CE reserves cached IDs before allocating new ones. Its allocator loads this file after onLoad.
    static int requiredStates(Path cache) throws IOException {
        int base = 0;
        int other = 0;
        if (Files.isRegularFile(cache)) {
            try (JsonReader reader = new JsonReader(Files.newBufferedReader(cache))) {
                reader.beginObject();
                while (reader.hasNext()) {
                    String state = reader.nextName();
                    reader.nextInt();
                    if (!state.startsWith("farmersdelight:")) other++;
                    else if (!SIGN.matcher(state).matches()) base++;
                }
                reader.endObject();
            } catch (IllegalStateException | NumberFormatException invalid) {
                throw new IOException("Invalid state cache " + cache, invalid);
            }
        }
        return Math.max(base, BASE_STATES) + other + SIGN_STATES;
    }
}
