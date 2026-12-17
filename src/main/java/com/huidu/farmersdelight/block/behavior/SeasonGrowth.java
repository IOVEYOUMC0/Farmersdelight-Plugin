package com.huidu.farmersdelight.block.behavior;

import com.huidu.farmersdelight.api.config.BehaviorArgRecorder;
import com.huidu.farmersdelight.api.config.BehaviorArguments;
import net.momirealms.craftengine.core.plugin.config.ConfigConstants;
import net.momirealms.craftengine.core.plugin.config.ConfigSection;
import net.momirealms.craftengine.core.plugin.config.KnownResourceException;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Immutable, per-definition natural growth rates. Never applied to bone meal. */
record SeasonGrowth(double base, Map<String, Double> rates) {

    static SeasonGrowth parse(ConfigSection section, float speed) {
        String path = section.path() + ".season-multipliers";
        checkRate(section.path() + ".grow-speed", speed);
        var args = section.values();
        if (args.containsKey("season-multipliers") && args.containsKey("season_multipliers")) {
            throw new KnownResourceException(ConfigConstants.PARSE_SECTION_FAILED, path, "duplicate season_multipliers");
        }
        Object raw = BehaviorArguments.raw(args, "season-multipliers");
        if (!BehaviorArguments.present(args, "season-multipliers")) {
            return new SeasonGrowth(speed, Map.of());
        }
        if (!(raw instanceof Map<?, ?> options)) {
            throw new KnownResourceException(ConfigConstants.PARSE_SECTION_FAILED, path, String.valueOf(raw));
        }
        BehaviorArgRecorder.recordSection("season-multipliers");
        Map<String, Double> rates = new HashMap<>();
        for (var option : options.entrySet()) {
            String node = path + "." + option.getKey();
            String name = String.valueOf(option.getKey()).toUpperCase(Locale.ROOT);
            String key = switch (name) {
                case "SPRING", "SUMMER", "WINTER", "FALL" -> name;
                case "AUTUMN" -> "FALL";
                default -> throw new KnownResourceException(ConfigConstants.PARSE_ENUM_FAILED, node, name,
                        "spring, summer, autumn/fall, winter");
            };
            double multiplier;
            try {
                multiplier = Double.parseDouble(String.valueOf(option.getValue()));
            } catch (NumberFormatException invalid) {
                throw new KnownResourceException(ConfigConstants.PARSE_DOUBLE_FAILED, node, invalid,
                        String.valueOf(option.getValue()));
            }
            checkRate(node, multiplier);
            double rate = speed * multiplier;
            checkRate(node, rate);
            if (rates.putIfAbsent(key, rate) != null) {
                throw new KnownResourceException(ConfigConstants.PARSE_SECTION_FAILED, node, "duplicate " + key);
            }
        }
        return new SeasonGrowth(speed, Map.copyOf(rates));
    }

    private static void checkRate(String node, double value) {
        if (!Double.isFinite(value)) {
            throw new KnownResourceException(ConfigConstants.PARSE_DOUBLE_FAILED, node, String.valueOf(value));
        }
        if (value < 0) {
            throw new KnownResourceException("number.no_less_than", node, String.valueOf(value), "0");
        }
    }

    double rate(String season) {
        return season == null ? base : rates.getOrDefault(season, base);
    }

    // CE adds whole stages plus a fractional roll. Bound the result before converting to an integer.
    static int nextAge(int age, int max, double rate, double roll) {
        if (age >= max || rate <= 0) return age;
        if (rate >= (double) max - age) return max;
        double whole = Math.floor(rate);
        return (int) (age + whole + (roll < rate - whole ? 1 : 0));
    }
}
