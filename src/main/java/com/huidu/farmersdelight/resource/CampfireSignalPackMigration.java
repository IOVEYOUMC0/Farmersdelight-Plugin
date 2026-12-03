package com.huidu.farmersdelight.resource;

import com.huidu.farmersdelight.api.tag.FarmersDelightTags;
import com.huidu.farmersdelight.util.Constants;
import com.huidu.farmersdelight.util.yaml.BukkitYamlValueWriter;
import com.huidu.farmersdelight.util.yaml.YamlFileTransaction;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class CampfireSignalPackMigration {
    private CampfireSignalPackMigration() {}

    static int apply(Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            return 0;
        }
        Object data;
        try {
            data = new Yaml(new SafeConstructor(new LoaderOptions())).load(Files.readString(file));
        } catch (YAMLException error) {
            throw new IOException(file + " is not valid YAML", error);
        }
        if (!(data instanceof Map<?, ?> root)) {
            return 0;
        }
        List<YamlFileTransaction.Edit> edits = new ArrayList<>();
        for (String section : List.of("block", "blocks")) {
            if (!(root.get(section) instanceof Map<?, ?> blocks)) {
                continue;
            }
            for (String id : List.of("farmersdelight:rice_bale", "farmersdelight:straw_bale")) {
                if (blocks.get(id) instanceof Map<?, ?> bale) {
                    addSignalBehavior(edits, section, id, bale);
                }
            }
        }
        if (edits.isEmpty()) {
            return 0;
        }
        var result = YamlFileTransaction.apply(file, edits, BukkitYamlValueWriter.INSTANCE, null);
        if (!result.written()) {
            throw new IOException(file + ": " + result.reason());
        }
        return 1;
    }

    private static void addSignalBehavior(List<YamlFileTransaction.Edit> edits, String section, String id,
                                          Map<?, ?> bale) {
        if (!(bale.get("settings") instanceof Map<?, ?> settings)
                || !(settings.get("tags") instanceof List<?> tags)
                || !tags.contains(FarmersDelightTags.BLOCK_CAMPFIRE_SIGNAL_SMOKE)) {
            return;
        }
        List<Object> behaviors = new ArrayList<>();
        Object existing = bale.get("behavior");
        if (existing instanceof List<?> list) {
            behaviors.addAll(list);
        } else if (existing instanceof Map<?, ?>) {
            behaviors.add(existing);
        } else if (existing != null) {
            return;
        }
        for (Object behavior : behaviors) {
            if (behavior instanceof Map<?, ?> map
                    && Constants.BEHAVIOR_CAMPFIRE_SIGNAL_SMOKE.equals(map.get("type"))) {
                return;
            }
        }
        behaviors.add(Map.of("type", Constants.BEHAVIOR_CAMPFIRE_SIGNAL_SMOKE));
        edits.add(new YamlFileTransaction.SetValue(List.of(section, id, "behavior"), behaviors));
    }
}
