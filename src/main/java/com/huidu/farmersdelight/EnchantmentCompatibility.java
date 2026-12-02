package com.huidu.farmersdelight;

import com.huidu.farmersdelight.api.enchant.FarmersDelightEnchantments;
import com.huidu.farmersdelight.api.util.DatapackSupport;
import com.huidu.farmersdelight.config.EnchantmentSettings;
import com.huidu.farmersdelight.datapack.FarmersDelightDatapacks;
import com.huidu.farmersdelight.i18n.I18n;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.event.enchantment.PrepareItemEnchantEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Owns the backstab enchant switch and the compatibility checks that can turn it off. */
final class EnchantmentCompatibility {

    private static final String HOST_PLUGIN_NAME = "CraftEngine";

    private final FarmersDelightPlugin plugin;
    private volatile EnchantmentSettings settings = EnchantmentSettings.defaults();
    private volatile boolean backstabEnabled;

    EnchantmentCompatibility(FarmersDelightPlugin plugin) {
        this.plugin = plugin;
    }

    EnchantmentSettings settings() {
        return settings;
    }

    boolean backstabEnabled() {
        return backstabEnabled;
    }

    void reload(ConfigurationSection section) {
        EnchantmentSettings loaded = EnchantmentSettings.load(section);
        settings = loaded;
        boolean backstab = loaded.isBackstabbingConfigured();
        if (backstab) {
            String conflict = detectTableConflict();
            List<String> foreign = detectForeign();
            if (conflict != null && loaded.autoDisableOnConflict()) {
                I18n.logWarning("plugin.backstab_disabled_conflict", "conflict", conflict);
                backstab = false;
            } else if (conflict == null && !foreign.isEmpty() && loaded.autoDisableOnConflict()
                    && loaded.disableOnCustomEnchantments()) {
                I18n.logWarning("plugin.backstab_disabled_custom_enchantments", "enchantments",
                        String.join(", ", foreign));
                backstab = false;
            } else if (conflict != null) {
                I18n.logInfo("plugin.backstab_forced_on", "conflict", conflict);
            } else if (!foreign.isEmpty()) {
                I18n.logInfo("plugin.backstab_kept_custom_enchantments", "enchantments",
                        String.join(", ", foreign));
            }
        }
        backstabEnabled = backstab;
    }

    void restore(EnchantmentSettings previousSettings, boolean previousBackstab) {
        settings = previousSettings;
        backstabEnabled = previousBackstab;
    }

    void recheckConflict() {
        EnchantmentSettings current = settings;
        if (current == null || !current.autoDisableOnConflict() || !backstabEnabled) {
            return;
        }
        String conflict = detectTableConflict();
        if (conflict != null) {
            I18n.logWarning("plugin.backstab_disabled_conflict", "conflict", conflict);
        } else if (current.disableOnCustomEnchantments()) {
            List<String> foreign = detectForeign();
            if (foreign.isEmpty()) {
                return;
            }
            I18n.logWarning("plugin.backstab_disabled_custom_enchantments", "enchantments",
                    String.join(", ", foreign));
        } else {
            return;
        }
        backstabEnabled = false;
        plugin.listenerRegistry().disableBackstabOnConflict(current);
    }

    void refreshSystem() {
        if (plugin.getServer().isStopping()) {
            return;
        }
        plugin.listenerRegistry().refreshEnchantmentFallback();
        plugin.listenerRegistry().reloadEnchantCandidates();
    }

    private String detectTableConflict() {
        for (RegisteredListener listener : PrepareItemEnchantEvent.getHandlerList().getRegisteredListeners()) {
            Plugin other = listener.getPlugin();
            if (other != plugin && other.isEnabled() && !HOST_PLUGIN_NAME.equals(other.getName())) {
                return other.getName();
            }
        }
        return null;
    }

    private Set<String> managedIds() {
        Set<String> ids = new HashSet<>();
        Path root;
        try {
            root = DatapackSupport.managedPack(plugin.getDataFolder().toPath(), FarmersDelightDatapacks.ENCHANT_PACK);
        } catch (RuntimeException ignored) {
            return ids;
        }
        Path data = root.resolve("data");
        if (!Files.isDirectory(data)) {
            return ids;
        }
        try (DirectoryStream<Path> namespaces = Files.newDirectoryStream(data)) {
            for (Path namespace : namespaces) {
                Path enchantmentDir = namespace.resolve("enchantment");
                if (!Files.isDirectory(enchantmentDir)) {
                    continue;
                }
                String namespaceName = namespace.getFileName().toString();
                try (DirectoryStream<Path> files = Files.newDirectoryStream(enchantmentDir, "*.json")) {
                    for (Path file : files) {
                        String name = file.getFileName().toString();
                        ids.add(namespaceName + ":" + name.substring(0, name.length() - ".json".length()));
                    }
                }
            }
        } catch (IOException ignored) {
            // Fall back to the registry answer when the managed datapack is unreadable.
        }
        return ids;
    }

    private List<String> detectForeign() {
        Map<String, Integer> counts = new TreeMap<>();
        Set<String> owned = managedIds();
        EnchantmentSettings current = settings;
        String backstabId = current == null ? null : current.backstabbing().id();
        Registry<Enchantment> registry = RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT);
        for (Enchantment enchantment : registry) {
            NamespacedKey key = registry.getKey(enchantment);
            if (key != null && !"minecraft".equals(key.getNamespace())
                    && !"farmersdelight".equals(key.getNamespace())
                    && !"craftengine".equals(key.getNamespace())
                    && !FarmersDelightEnchantments.isRegistered(key.asString())
                    && !owned.contains(key.asString())
                    && !key.asString().equals(backstabId)) {
                counts.merge(key.getNamespace(), 1, Integer::sum);
            }
        }
        List<String> described = new ArrayList<>(counts.size());
        counts.forEach((namespace, count) -> described.add(namespace + " (" + count + ")"));
        return described;
    }
}
