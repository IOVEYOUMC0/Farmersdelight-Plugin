package com.huidu.farmersdelight.resource;

import com.huidu.farmersdelight.util.yaml.YamlFileTransaction;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.ScalarNode;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.zip.ZipFile;

/** Migrate individual factory icons only when both the mapping and the installed artwork are known. */
public final class BuffHudPackMigration {
    private static final String CONFIG = "configuration/buff_hud.yml";

    private BuffHudPackMigration() {}

    public static int apply(ZipFile jar, Path root, String namespace) throws IOException {
        var manifest = jar.getEntry("META-INF/farmersdelight/buff-hud/" + namespace + ".properties");
        Path file = root.resolve(CONFIG);
        if (manifest == null || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return 0;
        String original = Files.readString(file);
        if (!original.contains("font/buff_hud/")) return 0;
        String prefix = "craftengine/" + namespace + "/";
        var config = jar.getEntry(prefix + CONFIG);
        if (config == null) return 0;
        Properties hashes = new Properties();
        try (var stream = jar.getInputStream(manifest)) {
            hashes.load(stream);
        }
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        Yaml yaml = new Yaml(new SafeConstructor(options));
        try (var stream = jar.getInputStream(config)) {
            if (!(yaml.load(original) instanceof Map<?, ?> installed)
                    || !(installed.get("images") instanceof Map<?, ?> images)
                    || !(yaml.load(stream) instanceof Map<?, ?> bundled)
                    || !(bundled.get("images") instanceof Map<?, ?> defaults)) return 0;
            var expected = new LinkedHashMap<Object, Object>(images);
            var nodes = child(yaml.compose(new StringReader(original)), "images");
            var replacements = new TreeMap<Integer, Replacement>();
            for (String name : hashes.stringPropertyNames()) {
                if (!name.matches("[a-z0-9_]+")) continue;
                String id = namespace + ":buff_hud_" + name;
                String oldPath = "font/buff_hud/" + name + ".png";
                String newPath = "font/buff_effect/" + name + ".png";
                Map<String, Object> legacy = Map.of("file", namespace + ":" + oldPath,
                        "height", 13, "ascent", 10, "font", namespace + ":buff_icons");
                if (!legacy.equals(images.get(id)) || !(defaults.get(id) instanceof Map<?, ?> next)
                        || !isLayeredIcon(next, namespace, newPath)) continue;
                if (!(child(nodes, id) instanceof MappingNode entry)
                        || !matchesArtwork(jar, root, namespace, oldPath, newPath, hashes.getProperty(name))) continue;
                stageScalars(original, entry, next, replacements);
                expected.put(id, next);
            }
            if (replacements.isEmpty()) return 0;
            StringBuilder text = new StringBuilder(original);
            replacements.descendingMap().forEach((start, edit) -> text.replace(start, edit.end(), edit.value()));
            var document = new LinkedHashMap<Object, Object>(installed);
            document.put("images", expected);
            if (!document.equals(yaml.load(text.toString()))) throw new IOException("Unexpected changes in " + file);
            YamlFileTransaction.replaceWithBackup(file, original, text.toString());
            return 1;
        } catch (YAMLException e) {
            throw new IOException("Invalid HUD mapping in " + file, e);
        }
    }

    private record Replacement(int end, String value) {}

    private static boolean isLayeredIcon(Map<?, ?> entry, String namespace, String path) {
        Object font = entry.get("font");
        if (!(namespace + ":buff_icons_9").equals(font) && !(namespace + ":buff_icons_10").equals(font)) return false;
        return entry.equals(Map.of("file", namespace + ":" + path, "height", 9, "ascent", 9, "font", font));
    }

    private static boolean matchesArtwork(ZipFile jar, Path root, String namespace, String oldPath,
                                          String newPath, String hash) throws IOException {
        String textures = "resourcepack/assets/" + namespace + "/textures/";
        Path oldImage = root.resolve(textures + oldPath);
        Path newImage = root.resolve(textures + newPath);
        var target = jar.getEntry("craftengine/" + namespace + "/" + textures + newPath);
        if (target == null || !Files.isRegularFile(oldImage, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(newImage, LinkOption.NOFOLLOW_LINKS)
                || Files.size(newImage) != target.getSize() || !hash.equals(sha256(oldImage))) return false;
        try (var image = jar.getInputStream(target)) {
            return Arrays.equals(image.readAllBytes(), Files.readAllBytes(newImage));
        }
    }

    // Only replace scalar spans. Keep quoted keys, comments, order and line endings.
    private static void stageScalars(String text, MappingNode entry, Map<?, ?> next,
                                     Map<Integer, Replacement> replacements) throws IOException {
        for (var pair : entry.getValue()) {
            if (!(pair.getKeyNode() instanceof ScalarNode key)
                    || !(pair.getValueNode() instanceof ScalarNode value) || !next.containsKey(key.getValue())) {
                throw new IOException("Unsupported HUD mapping at " + pair.getKeyNode().getStartMark());
            }
            int start = text.offsetByCodePoints(0, value.getStartMark().getIndex());
            int end = text.offsetByCodePoints(0, value.getEndMark().getIndex());
            replacements.put(start, new Replacement(end, next.get(key.getValue()).toString()));
        }
    }

    private static Node child(Node node, String key) {
        if (node instanceof MappingNode map) {
            for (var pair : map.getValue()) {
                if (pair.getKeyNode() instanceof ScalarNode name && key.equals(name.getValue())) {
                    return pair.getValueNode();
                }
            }
        }
        return null;
    }

    private static String sha256(Path file) throws IOException {
        try (var input = Files.newInputStream(file)) {
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            for (int n; (n = input.read(buffer)) != -1;) digest.update(buffer, 0, n);
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
