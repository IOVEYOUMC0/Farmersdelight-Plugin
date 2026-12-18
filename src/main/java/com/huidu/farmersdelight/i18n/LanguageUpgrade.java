package com.huidu.farmersdelight.i18n;

import com.huidu.farmersdelight.api.config.ConfigFileUpdater;
import com.huidu.farmersdelight.util.yaml.YamlFileTransaction;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Properties;

/** Fill missing language keys without replacing custom parent values or edited translations. */
public final class LanguageUpgrade {
    private LanguageUpgrade() {}

    static Properties previousDefaults(String locale) throws IOException {
        Properties hashes = new Properties();
        try (InputStream input = LanguageUpgrade.class.getResourceAsStream(
                "/META-INF/farmersdelight/lang/" + locale + ".properties")) {
            if (input != null) hashes.load(input);
        }
        return hashes;
    }

    public static boolean merge(Path file, YamlConfiguration bundled, Properties hashes)
            throws IOException, InvalidConfigurationException {
        String original = Files.readString(file);
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        new Yaml(new SafeConstructor(options)).load(original);
        YamlConfiguration current = new YamlConfiguration();
        current.loadFromString(original);
        boolean changed = false;
        for (String key : bundled.getKeys(true)) {
            if (bundled.isConfigurationSection(key)) continue;
            Object value = current.get(key);
            if (value != null) {
                String known = hashes.getProperty(key);
                if (known == null || !(value instanceof String text) || value.equals(bundled.get(key))) continue;
                // A key may have shipped with several different defaults.
                if (!Arrays.asList(known.split(",")).contains(sha256(text))) continue;
            } else if (conflictingParent(current, key)) {
                continue;
            }
            current.set(key, bundled.get(key));
            changed = true;
        }
        if (changed) {
            ConfigFileUpdater.tidy(current);
            YamlFileTransaction.replaceWithBackup(file, original, current.saveToString());
        }
        return changed;
    }

    private static boolean conflictingParent(YamlConfiguration lang, String key) {
        for (int i = key.indexOf('.'); i >= 0; i = key.indexOf('.', i + 1)) {
            String parent = key.substring(0, i);
            if (lang.contains(parent) && !lang.isConfigurationSection(parent)) return true;
        }
        return false;
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
