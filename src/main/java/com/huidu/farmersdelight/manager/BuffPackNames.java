package com.huidu.farmersdelight.manager;

import com.google.gson.JsonParser;
import com.huidu.farmersdelight.api.buff.CustomBuff;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.WeakHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Client pack keys are not necessarily registered with the server's translator. */
public final class BuffPackNames {
    // Weak keys and string-only values let the JVM release a disabled provider's class loader.
    private static final Map<ClassLoader, Map<String, Map<String, String>>> PACKS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private BuffPackNames() {}

    static String lookup(CustomBuff buff, String key, String locale) {
        String id = buff.id();
        int separator = id.indexOf(':');
        if (separator < 1) return "";
        String namespace = id.substring(0, separator);
        if (!namespace.matches("[a-z0-9_-][a-z0-9_.-]*")) return "";
        return lookup(buff.getClass(), namespace, key, locale);
    }

    public static String bundled(String key, String locale) {
        return lookup(BuffPackNames.class, "farmersdelight", key, locale);
    }

    private static String lookup(Class<?> provider, String namespace, String key, String locale) {
        String language = locale != null && locale.toLowerCase(Locale.ROOT).startsWith("zh") ? "zh_cn" : "en_us";
        String path = "/craftengine/" + namespace + "/resourcepack/assets/" + namespace + "/lang/" + language + ".json";
        var files = PACKS.computeIfAbsent(provider.getClassLoader(), ignored -> new ConcurrentHashMap<>());
        return files.computeIfAbsent(path, file -> read(provider, file)).getOrDefault(key, "");
    }

    private static Map<String, String> read(Class<?> provider, String path) {
        try (var input = provider.getResourceAsStream(path)) {
            if (input == null) return Map.of();
            var json = JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8));
            if (!json.isJsonObject()) return Map.of();
            Map<String, String> names = new HashMap<>();
            for (var entry : json.getAsJsonObject().entrySet()) {
                var value = entry.getValue();
                if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
                    names.put(entry.getKey(), value.getAsString());
                }
            }
            return Map.copyOf(names);
        } catch (IOException | RuntimeException unavailable) {
            return Map.of();
        }
    }
}
