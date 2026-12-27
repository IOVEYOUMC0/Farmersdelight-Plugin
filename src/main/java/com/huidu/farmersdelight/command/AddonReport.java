package com.huidu.farmersdelight.command;

import com.huidu.farmersdelight.api.FarmersDelightApi;
import com.huidu.farmersdelight.api.addon.AddonDescription;
import com.huidu.farmersdelight.api.addon.FarmersDelightAddons;
import com.huidu.farmersdelight.api.buff.CustomBuffRegistry;
import com.huidu.farmersdelight.api.registry.ContentRegistration;
import com.huidu.farmersdelight.api.statistics.FarmersDelightStatistics;
import com.huidu.farmersdelight.api.util.DebugToolRegistry;
import org.bukkit.plugin.Plugin;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Predicate;

record AddonReport(String name, String version, State state, Compatibility compatibility,
                   int missingRevision, String missingFeature) {
    enum State { REGISTERED, DEPENDENCY, DISABLED }
    enum Compatibility { COMPATIBLE, MISSING_API, UNKNOWN }

    AddonReport(String name, String version, State state, Compatibility compatibility) {
        this(name, version, state, compatibility, 0, null);
    }

    record Summary(int enabled, int compatible, int missingApi, int unverified, int disabled, int related) {
        static Summary of(List<AddonReport> addons) {
            int enabled = 0;
            int compatible = 0;
            int missingApi = 0;
            int unverified = 0;
            int disabled = 0;
            int related = 0;
            for (AddonReport addon : addons) {
                switch (addon.state()) {
                    case REGISTERED -> {
                        enabled++;
                        switch (addon.compatibility()) {
                            case COMPATIBLE -> compatible++;
                            case MISSING_API -> missingApi++;
                            case UNKNOWN -> unverified++;
                        }
                    }
                    case DISABLED -> disabled++;
                    case DEPENDENCY -> related++;
                }
            }
            return new Summary(enabled, compatible, missingApi, unverified, disabled, related);
        }

        // Custom translations may still use count (enabled on version, compatible on doctor) and total.
        Map<String, Integer> placeholders(int legacyCount) {
            return Map.of("enabled", enabled, "compatible", compatible, "missing", missingApi,
                    "unverified", unverified, "disabled", disabled, "related", related,
                    "count", legacyCount, "total", enabled);
        }
    }

    @SuppressWarnings("deprecation")
    static List<AddonReport> collect(Plugin fd) {
        FarmersDelightApi api = FarmersDelightApi.get();
        Set<ClassLoader> providers = Collections.newSetFromMap(new IdentityHashMap<>());
        DebugToolRegistry.all().forEach(ext -> providers.add(ext.getClass().getClassLoader()));
        CustomBuffRegistry.all().forEach(buff -> providers.add(buff.getClass().getClassLoader()));
        api.recipeTypes().forEach(type -> providers.add(type.getClass().getClassLoader()));
        providers.remove(fd.getClass().getClassLoader());
        Set<Plugin> owners = Collections.newSetFromMap(new IdentityHashMap<>());
        owners.addAll(ContentRegistration.registeredOwners());
        owners.addAll(FarmersDelightStatistics.get().registeredOwners());
        return collect(fd, fd.getServer().getPluginManager().getPlugins(), providers,
                owners, FarmersDelightAddons::description, api.apiVersion(), api::hasFeature);
    }

    static List<AddonReport> collect(Plugin fd, Plugin[] plugins, Set<ClassLoader> providers,
                                     Set<Plugin> owners, Function<Plugin, AddonDescription> descriptions, int revision,
                                     Predicate<String> features) {
        Map<String, AddonReport> result = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Plugin plugin : plugins) {
            if (plugin == fd) continue;
            var meta = plugin.getPluginMeta();
            String name = plugin.getName();
            AddonDescription description = descriptions.apply(plugin);
            boolean registered = description != null || owners.contains(plugin)
                    || providers.contains(plugin.getClass().getClassLoader());
            if (!registered && !meta.getPluginDependencies().stream().anyMatch(fd.getName()::equalsIgnoreCase)
                    && !meta.getPluginSoftDependencies().stream().anyMatch(fd.getName()::equalsIgnoreCase)) continue;
            State state = !plugin.isEnabled() ? State.DISABLED : registered ? State.REGISTERED : State.DEPENDENCY;
            result.merge(name, inspect(name, meta.getVersion(), state, description, revision, features),
                    (a, b) -> a.state.ordinal() <= b.state.ordinal() ? a : b);
        }
        return List.copyOf(result.values());
    }

    private static AddonReport inspect(String name, String version, State state, AddonDescription description,
                                       int revision, Predicate<String> features) {
        if (description == null) return new AddonReport(name, version, state, Compatibility.UNKNOWN);
        // Keep the declaration's short-circuit order and capture the failed check without probing twice.
        class FeatureProbe implements Predicate<String> {
            String missing;

            @Override
            public boolean test(String id) {
                if (features.test(id)) return true;
                missing = id;
                return false;
            }
        }
        var probe = new FeatureProbe();
        if (description.supports(revision, probe)) return new AddonReport(name, version, state, Compatibility.COMPATIBLE);
        return new AddonReport(name, version, state, Compatibility.MISSING_API,
                probe.missing == null ? description.minimumApiRevision() : 0, probe.missing);
    }
}
