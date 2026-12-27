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

record AddonReport(String name, String version, State state, Compatibility compatibility) {
    enum State { REGISTERED, DEPENDENCY, DISABLED }
    enum Compatibility { COMPATIBLE, MISSING_API, UNKNOWN }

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
            Compatibility compatibility = Compatibility.UNKNOWN;
            if (description != null) {
                compatibility = description.supports(revision, features)
                        ? Compatibility.COMPATIBLE : Compatibility.MISSING_API;
            }
            result.merge(name, new AddonReport(name, meta.getVersion(), state, compatibility),
                    (a, b) -> a.state.ordinal() <= b.state.ordinal() ? a : b);
        }
        return List.copyOf(result.values());
    }
}
