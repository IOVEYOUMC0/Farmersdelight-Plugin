package com.huidu.farmersdelight.compat;

import org.bukkit.World;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.Optional;

/** Public API lookups are cached for the lifetime of the selected optional plugin. */
@FunctionalInterface
interface SeasonProvider {
    String REALISTIC = "RealisticSeasons";
    String ADVANCED = "AdvancedSeasons";

    String read(World world) throws ReflectiveOperationException;

    static SeasonProvider bind(Plugin plugin) throws ReflectiveOperationException {
        ClassLoader loader = plugin.getClass().getClassLoader();
        return switch (plugin.getName()) {
            case REALISTIC -> realistic(Class.forName("me.casperge.realisticseasons.api.SeasonsAPI", false, loader));
            case ADVANCED -> advanced(Class.forName("net.advancedplugins.seasons.api.calendar.WorldCalendar", false, loader));
            default -> throw new IllegalArgumentException(plugin.getName());
        };
    }

    static SeasonProvider realistic(Class<?> api) throws NoSuchMethodException {
        Method instance = api.getMethod("getInstance");
        Method getSeason = api.getMethod("getSeason", World.class);
        return world -> {
            Object service = instance.invoke(null);
            return service == null ? null : seasonName(getSeason.invoke(service, world));
        };
    }

    static SeasonProvider advanced(Class<?> calendar) throws NoSuchMethodException {
        Method of = calendar.getMethod("of", World.class);
        Method snapshot = calendar.getMethod("calendarSnapshot");
        Method current = snapshot.getReturnType().getMethod("currentSeason");
        Method type = current.getReturnType().getMethod("seasonType");
        return world -> {
            Object result = of.invoke(null, world);
            if (!(result instanceof Optional<?> found) || found.isEmpty()) return null;
            Object date = snapshot.invoke(found.get());
            Object season = date == null ? null : current.invoke(date);
            return season == null ? null : seasonName(type.invoke(season));
        };
    }

    private static String seasonName(Object value) {
        if (!(value instanceof Enum<?> season)) return null;
        return switch (season.name()) {
            case "SPRING", "SUMMER", "FALL", "WINTER" -> season.name();
            case "AUTUMN" -> "FALL";
            default -> null;
        };
    }
}
