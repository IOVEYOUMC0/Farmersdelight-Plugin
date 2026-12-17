package com.huidu.farmersdelight.api.resource;

import com.huidu.farmersdelight.api.FarmersDelightApi;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.resource.BuffHudPackMigration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Installs missing namespace files. Packs can opt into the framed HUD icon migration with a hash manifest.
 */
public final class CraftEngineResources {

    private static final Pattern NAMESPACE = Pattern.compile("[a-z0-9_.-]+");

    private CraftEngineResources() {
    }

    /** Completes the namespace and applies the pack's optional HUD migration. */
    public static int release(JavaPlugin plugin, String namespace) {
        return release(plugin, namespace, true);
    }

    /**
     * When false, an existing namespace is skipped but a missing namespace is still installed.
     */
    public static int release(JavaPlugin plugin, String namespace, boolean completeExisting) {
        if (plugin == null) {
            return 0;
        }
        try {
            Path pluginsDirectory = plugin.getDataFolder().toPath().getParent();
            if (pluginsDirectory == null) {
                return 0;
            }
            URI source = plugin.getClass().getProtectionDomain().getCodeSource().getLocation().toURI();
            Path jar = Path.of(source);
            if (!Files.isRegularFile(jar)) {
                return 0;
            }
            int changed = release(jar, pluginsDirectory, namespace, completeExisting);
            if (changed > 0) {
                plugin.getLogger().info(FarmersDelightApi.consoleMessage("plugin.craftengine_pack_released",
                        "namespace", namespace, "count", changed));
            }
            return changed;
        } catch (Exception e) {
            I18n.logWarning("plugin.craftengine_release_failed", "namespace", namespace,
                    "error", e.getMessage());
            return 0;
        }
    }

    static int release(Path jar, Path pluginsDirectory, String namespace, boolean completeExisting)
            throws IOException {
        if (namespace == null || !NAMESPACE.matcher(namespace).matches()) {
            throw new IllegalArgumentException("Invalid CraftEngine namespace: " + namespace);
        }
        Path resourcesRoot = pluginsDirectory.resolve("CraftEngine").resolve("resources").normalize();
        Path targetRoot = resourcesRoot.resolve(namespace).normalize();
        if (!targetRoot.startsWith(resourcesRoot)) {
            return 0;
        }
        if (Files.exists(targetRoot) && !completeExisting) {
            return 0;
        }

        String prefix = "craftengine/" + namespace + "/";
        int copied;
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            boolean existing = Files.exists(targetRoot);
            copied = copyEntries(zip, prefix, targetRoot, !existing);
            if (existing && completeExisting) {
                copied += BuffHudPackMigration.apply(zip, targetRoot, namespace);
            }
        }
        return copied;
    }

    private static int copyEntries(ZipFile zip, String prefix, Path targetRoot, boolean installAll)
            throws IOException {
        int copied = 0;
        var entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            if (entry.isDirectory() || !entry.getName().startsWith(prefix)) {
                continue;
            }
            Path target = targetRoot.resolve(entry.getName().substring(prefix.length())).normalize();
            if (!target.startsWith(targetRoot) || (!installAll && Files.exists(target))) {
                continue;
            }
            Files.createDirectories(target.getParent());
            try (InputStream input = zip.getInputStream(entry)) {
                Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING);
                copied++;
            }
        }
        return copied;
    }
}
