package com.huidu.farmersdelight.command;

import com.huidu.farmersdelight.api.FarmersDelightApi;
import com.huidu.farmersdelight.api.buff.CustomBuffRegistry;
import com.huidu.farmersdelight.api.registry.ContentRegistration;
import com.huidu.farmersdelight.api.statistics.FarmersDelightStatistics;
import com.huidu.farmersdelight.api.util.DebugToolRegistry;
import org.bukkit.plugin.Plugin;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;

record AddonReport(String name, String version, State state, Compatibility compatibility) {
    enum State { REGISTERED, DEPENDENCY, DISABLED }
    enum Compatibility { COMPATIBLE, MISSING_API, UNKNOWN }

    // Match known entry points, never infer an API requirement from a soft dependency or version string.
    private static final Map<String, String> STATIONS = Map.of(
            "com.huidu.barbequesdelight.BarbequesDelight", "barbequesdelight",
            "com.huidu.endsdelight.EndsDelight", "endsdelight",
            "com.huidu.brewinandchewin.BrewinChewinPlugin", "brewinandchewin",
            "com.huidu.crabbersdelight.CrabbersDelightPlugin", "crabbersdelight",
            "com.huidu.fruitsdelight.FruitsDelightPlugin", "fruitsdelight");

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
                owners, api.addonBlockNamespaces(), api.apiVersion(), api::hasFeature);
    }

    static List<AddonReport> collect(Plugin fd, Plugin[] plugins, Set<ClassLoader> providers,
                                     Set<Plugin> owners, Set<String> namespaces, int revision,
                                     Predicate<String> features) {
        Map<String, AddonReport> result = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Plugin plugin : plugins) {
            if (plugin == fd) continue;
            var meta = plugin.getPluginMeta();
            String name = plugin.getName();
            String namespace = STATIONS.get(meta.getMainClass());
            boolean known = namespace != null && namespace.equals(name.toLowerCase(Locale.ROOT));
            // Paper omits dependencies that do not join the classpath from both dependency lists.
            boolean standalone = name.equalsIgnoreCase("VillagersDelight")
                    && meta.getMainClass().equals("com.huidu.villagersdelight.core.VillagersDelightPlugin");
            boolean registered = owners.contains(plugin) || providers.contains(plugin.getClass().getClassLoader())
                    || known && namespaces.contains(namespace);
            if (!registered && !known && !standalone && !meta.getPluginDependencies().stream().anyMatch(fd.getName()::equalsIgnoreCase)
                    && !meta.getPluginSoftDependencies().stream().anyMatch(fd.getName()::equalsIgnoreCase)) continue;
            State state = !plugin.isEnabled() ? State.DISABLED : registered ? State.REGISTERED : State.DEPENDENCY;
            Compatibility compatibility = Compatibility.UNKNOWN;
            if (known && state == State.REGISTERED) {
                boolean needsSettlement = namespace.equals("endsdelight") || namespace.equals("barbequesdelight");
                boolean available = revision >= 4 && features.test("compat-ce") && features.test("item-delivery-receipts")
                        && (!needsSettlement || features.test("region-task-settlement"));
                compatibility = available ? Compatibility.COMPATIBLE : Compatibility.MISSING_API;
            }
            result.merge(name, new AddonReport(name, meta.getVersion(), state, compatibility),
                    (a, b) -> a.state.ordinal() <= b.state.ordinal() ? a : b);
        }
        return List.copyOf(result.values());
    }
}
