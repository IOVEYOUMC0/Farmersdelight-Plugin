package com.huidu.farmersdelight.food;

import com.huidu.farmersdelight.api.content.ContentId;
import com.huidu.farmersdelight.api.food.FoodEffectInfo;
import com.huidu.farmersdelight.effect.FoodBuffFunction;
import com.huidu.farmersdelight.util.scheduler.SchedulerAdapter;
import net.momirealms.craftengine.core.item.ItemDefinition;
import net.momirealms.craftengine.core.plugin.CraftEngine;
import net.momirealms.craftengine.core.plugin.config.IdConfigParser;
import net.momirealms.craftengine.core.plugin.context.EventTrigger;
import net.momirealms.craftengine.core.plugin.context.function.PotionEffectFunction;
import net.momirealms.craftengine.core.plugin.context.function.RunFunction;
import net.momirealms.craftengine.core.util.Key;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

/**
 * CE stores "on: consume / functions" in a RunFunction with opaque children.
 * Read only literal metadata for events that match the loaded definition's shape.
 * No function, condition, template argument or number provider is executed here.
 */
final class FoodConsumptions {
    private static final Pattern CHANCE = Pattern.compile("random\\(\\)\\s*<\\s*(0(?:\\.\\d+)?|1(?:\\.0+)?)");
    private static final FoodEffectInfo UNKNOWN = new FoodEffectInfo(FoodProfiles.DYNAMIC, null, null, null, true);
    enum Shape { RUN, POTION, BUFF, OTHER }
    record Source(Path file, List<Shape> events) {}

    /** Global scheduler only. A CE/FD reload replaces the cache, a recipe-only rebuild can reuse it. */
    static final class Cache {
        private Map<String, Source> sources = Map.of();
        private CompletableFuture<Map<String, List<FoodEffectInfo>>> result = CompletableFuture.completedFuture(Map.of());

        CompletableFuture<Map<String, List<FoodEffectInfo>>> load(Map<String, Source> pending, SchedulerAdapter scheduler) {
            if (sources.equals(pending)) return result;
            var copy = Map.copyOf(pending);
            var next = new CompletableFuture<Map<String, List<FoodEffectInfo>>>();
            if (copy.isEmpty()) next.complete(Map.of());
            else if (!scheduler.tryRunAsync(() -> {
                try {
                    next.complete(read(copy));
                } finally {
                    // The global batch must still finish if the optional metadata pass fails.
                    if (!next.isDone()) next.complete(Map.of());
                }
            })) {
                return CompletableFuture.completedFuture(Map.of());
            }
            sources = copy;
            return result = next;
        }
    }

    static IdConfigParser itemParser() {
        try {
            for (var parser : CraftEngine.instance().itemManager().parsers()) {
                if (parser instanceof IdConfigParser ids && Key.ce("item").equals(ids.type())) return ids;
            }
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
        return null;
    }

    static void collect(Map<String, Source> sources, IdConfigParser parser, Key key, ItemDefinition definition) {
        if (parser == null) return;
        var functions = definition.eventFunctions(EventTrigger.CONSUME);
        if (functions == null || functions.isEmpty() || functions.size() > 64) return;
        Path path = parser.pathById(key);
        if (path == null) return;
        var shapes = functions.stream().map(function -> function instanceof RunFunction<?> ? Shape.RUN
                : function instanceof PotionEffectFunction<?> ? Shape.POTION
                : function instanceof FoodBuffFunction<?> ? Shape.BUFF : Shape.OTHER).toList();
        if (shapes.contains(Shape.RUN) || shapes.contains(Shape.POTION)) {
            sources.put(key.toString(), new Source(path, shapes));
        }
    }

    static Map<String, List<FoodEffectInfo>> read(Map<String, Source> sources) {
        var files = new HashMap<Path, List<String>>();
        sources.forEach((id, source) -> files.computeIfAbsent(source.file(), ignored -> new ArrayList<>()).add(id));
        var result = new HashMap<String, List<FoodEffectInfo>>();
        files.forEach((path, ids) -> {
            try (var input = Files.newBufferedReader(path)) {
                var options = new LoaderOptions();
                options.setAllowDuplicateKeys(false);
                Object data = new Yaml(new SafeConstructor(options)).load(input);
                if (!(data instanceof Map<?, ?> root)) return;
                for (String id : ids) {
                    var events = events(root, id);
                    var expected = sources.get(id).events();
                    if (events.size() != expected.size()) continue;
                    var effects = new ArrayList<FoodEffectInfo>();
                    boolean matches = true;
                    for (int i = 0; i < events.size(); i++) {
                        var event = events.get(i);
                        if (shape(event) != expected.get(i)) {
                            matches = false;
                            break;
                        }
                        describe(event, 1d, effects, 0);
                    }
                    if (matches && !effects.isEmpty()) result.put(id, List.copyOf(effects));
                }
            } catch (IOException | RuntimeException ignored) {
                // Missing, edited or unsupported source. Keep the opaque-event fallback for this file.
            }
        });
        return Map.copyOf(result);
    }

    private static List<Map<?, ?>> events(Map<?, ?> root, String id) {
        var item = section(root, "item", id);
        if (item == null) return List.of();
        var events = new ArrayList<Map<?, ?>>();
        var templates = values(first(item, "template", "templates"));
        if (templates.size() > 32) return List.of();
        for (var name : templates) {
            if (!(name instanceof String key)) return List.of();
            var template = section(root, "template", key);
            if (template == null || first(template, "template", "templates") != null
                    || !append(template, events)) return List.of();
        }
        return append(item, events) ? events : List.of();
    }

    private static Map<?, ?> section(Map<?, ?> root, String type, String id) {
        for (String key : List.of(type, type + "s")) {
            if (root.get(key) instanceof Map<?, ?> map && map.get(id) instanceof Map<?, ?> entry) return entry;
        }
        return null;
    }

    /** Only direct events and same-file, literal, one-level templates have unambiguous static metadata. */
    private static boolean append(Map<?, ?> input, List<Map<?, ?>> result) {
        if (input.containsKey("overrides") || input.containsKey("merges") || input.containsKey("arguments")) return false;
        Object events = first(input, "events", "event");
        if (events == null) return true;
        boolean keyed = events instanceof Map<?, ?>;
        var entries = values(keyed ? ((Map<?, ?>) events).get("consume") : events);
        if (entries.size() > 128) return false;
        for (Object entry : entries) {
            if (!(entry instanceof Map<?, ?> event)) return false;
            // SnakeYAML's YAML 1.1 resolver maps an unquoted 'on' key to true.
            Object trigger = event.containsKey("on") ? event.get("on") : event.get(Boolean.TRUE);
            if (keyed || values(trigger).contains("consume")) result.add(event);
        }
        return result.size() <= 64;
    }

    private static Shape shape(Map<?, ?> event) {
        if (event.get("type") == null && event.containsKey("functions")) return Shape.RUN;
        return switch (String.valueOf(event.get("type"))) {
            case "run", "craftengine:run" -> Shape.RUN;
            case "potion_effect", "craftengine:potion_effect" -> Shape.POTION;
            case "farmersdelight:comfort", "farmersdelight:nourishment" -> Shape.BUFF;
            default -> Shape.OTHER;
        };
    }

    private static void describe(Map<?, ?> event, Double inherited, List<FoodEffectInfo> result, int depth) {
        if (result.size() >= 64 || depth > 4) {
            unknown(result);
            return;
        }
        var chance = probability(event, inherited);
        switch (shape(event)) {
            case RUN -> {
                var actions = values(event.get("functions"));
                if (actions.isEmpty() || actions.size() > 64 || depth != 0 && actions.size() > 1) {
                    unknown(result);
                    return;
                }
                for (var child : actions) {
                    if (child instanceof Map<?, ?> nested) describe(nested, chance, result, depth + 1);
                    else unknown(result);
                }
            }
            case POTION -> {
                Object effect = first(event, "potion_effect", "potion-effect");
                Object target = event.get("target");
                if (!(effect instanceof String id) || target != null && !"self".equals(target) && !"@s".equals(target)) {
                    unknown(result);
                    return;
                }
                if (!id.contains(":")) id = "minecraft:" + id;
                if (ContentId.parseOrNull(id) == null) {
                    unknown(result);
                    return;
                }
                Integer amplifier = number(event, "amplifier", 0);
                Integer ticks = number(event, "duration", 20);
                Integer level = amplifier == null || amplifier < 0 || amplifier == Integer.MAX_VALUE ? null : amplifier + 1;
                if (ticks != null && ticks < -1) ticks = null;
                result.add(new FoodEffectInfo(id, level, ticks, chance, chance == null || level == null || ticks == null));
            }
            case BUFF -> result.add(FoodBuffFunction.description((String) event.get("type"),
                    number(event, "duration", 90), number(event, "level", 1), chance));
            default -> unknown(result);
        }
    }

    private static Double probability(Map<?, ?> event, Double inherited) {
        var conditions = values(first(event, "conditions", "condition"));
        if (conditions.isEmpty() || inherited == null) return inherited;
        if (conditions.size() == 1 && conditions.getFirst() instanceof Map<?, ?> condition
                && "expression".equals(condition.get("type")) && condition.size() == 2
                && condition.get("expression") instanceof String expression) {
            var match = CHANCE.matcher(expression.trim());
            if (match.matches()) return inherited * Double.parseDouble(match.group(1));
        }
        return null;
    }

    private static Integer number(Map<?, ?> event, String key, int fallback) {
        Object value = event.get(key);
        if (value == null) return fallback;
        if (!(value instanceof Number number)) return null;
        double input = number.doubleValue();
        return input >= Integer.MIN_VALUE && input <= Integer.MAX_VALUE ? (int) Math.floor(input) : null;
    }

    private static void unknown(List<FoodEffectInfo> effects) {
        if (!effects.contains(UNKNOWN)) effects.add(UNKNOWN);
    }

    private static List<?> values(Object value) {
        return value == null ? List.of() : value instanceof List<?> list ? list : List.of(value);
    }

    private static Object first(Map<?, ?> map, String first, String other) {
        return map.containsKey(first) ? map.get(first) : map.get(other);
    }

    private FoodConsumptions() {}
}
