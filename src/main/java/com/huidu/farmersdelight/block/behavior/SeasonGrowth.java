package com.huidu.farmersdelight.block.behavior;

import com.huidu.farmersdelight.api.config.BehaviorArgRecorder;
import com.huidu.farmersdelight.api.config.BehaviorArguments;
import com.huidu.farmersdelight.util.BlockStateMatcherSupport;
import net.momirealms.craftengine.core.plugin.config.ConfigConstants;
import net.momirealms.craftengine.core.plugin.config.ConfigSection;
import net.momirealms.craftengine.core.plugin.config.KnownResourceException;
import net.momirealms.craftengine.core.util.Key;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Immutable, per-definition natural growth rates. Never applied to bone meal. */
record SeasonGrowth(double base, Map<String, Double> rates, Map<Key, Double> soilMultipliers) {

    static SeasonGrowth parse(ConfigSection section, float speed) {
        checkRate(section.path() + ".grow-speed", speed);
        double maxRate = speed;
        Map<String, Double> rates = new HashMap<>();
        var seasonOptions = BehaviorArguments.raw(section.values(), "season-multipliers");
        for (var option : options(section, "season-multipliers", seasonOptions).entrySet()) {
            String node = section.path() + ".season-multipliers." + option.getKey();
            String name = String.valueOf(option.getKey()).toUpperCase(Locale.ROOT);
            String key = switch (name) {
                case "SPRING", "SUMMER", "WINTER", "FALL" -> name;
                case "AUTUMN" -> "FALL";
                default -> throw new KnownResourceException(ConfigConstants.PARSE_ENUM_FAILED, node, name,
                        "spring, summer, autumn/fall, winter");
            };
            double rate = speed * multiplier(node, option.getValue());
            checkRate(node, rate);
            if (rates.putIfAbsent(key, rate) != null) {
                throw new KnownResourceException(ConfigConstants.PARSE_SECTION_FAILED, node, "duplicate " + key);
            }
            maxRate = Math.max(maxRate, rate);
        }
        Map<Key, Double> soils = new HashMap<>();
        var soilOptions = BehaviorArguments.raw(section.values(), "soil-multipliers");
        for (var option : options(section, "soil-multipliers", soilOptions).entrySet()) {
            String node = section.path() + ".soil-multipliers." + option.getKey();
            if (!(option.getKey() instanceof String id) || !BlockStateMatcherSupport.validKey(id)
                    || id.startsWith("minecraft:")) {
                throw new KnownResourceException(ConfigConstants.PARSE_IDENTIFIER_FAILED, node, String.valueOf(option.getKey()));
            }
            double factor = multiplier(node, option.getValue());
            // Every rate is non-negative, so the largest also bounds all season/soil combinations.
            checkRate(node, maxRate * factor);
            soils.put(Key.of(id), factor);
        }
        return new SeasonGrowth(speed, Map.copyOf(rates), Map.copyOf(soils));
    }

    private static Map<?, ?> options(ConfigSection section, String key, Object raw) {
        var args = section.values();
        String alias = key.replace('-', '_');
        String path = section.path() + "." + key;
        if (args.containsKey(key) && args.containsKey(alias)) {
            throw new KnownResourceException(ConfigConstants.PARSE_SECTION_FAILED, path, "duplicate " + alias);
        }
        if (!BehaviorArguments.present(args, key)) return Map.of();
        if (!(raw instanceof Map<?, ?> options)) {
            throw new KnownResourceException(ConfigConstants.PARSE_SECTION_FAILED, path, String.valueOf(raw));
        }
        BehaviorArgRecorder.recordSection(key);
        return options;
    }

    private static double multiplier(String node, Object raw) {
        try {
            double value = Double.parseDouble(String.valueOf(raw));
            checkRate(node, value);
            return value;
        } catch (NumberFormatException invalid) {
            throw new KnownResourceException(ConfigConstants.PARSE_DOUBLE_FAILED, node, invalid, String.valueOf(raw));
        }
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

    double withSoil(double rate, Key soil) {
        Double factor = soil == null ? null : soilMultipliers.get(soil);
        return factor == null ? rate : rate * factor;
    }

    // CE adds whole stages plus a fractional roll. Bound the result before converting to an integer.
    static int nextAge(int age, int max, double rate, double roll) {
        if (age >= max || rate <= 0) return age;
        if (rate >= (double) max - age) return max;
        double whole = Math.floor(rate);
        return (int) (age + whole + (roll < rate - whole ? 1 : 0));
    }
}
