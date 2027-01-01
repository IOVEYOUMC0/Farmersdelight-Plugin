package com.huidu.farmersdelight.block.behavior;

import com.huidu.farmersdelight.api.config.BehaviorArgRecorder;
import net.momirealms.craftengine.core.block.behavior.BonemealableBlock;
import net.momirealms.craftengine.core.block.behavior.RandomTickBlock;
import net.momirealms.craftengine.core.plugin.config.ConfigConstants;
import net.momirealms.craftengine.core.plugin.config.ConfigSection;
import net.momirealms.craftengine.core.plugin.config.KnownResourceException;
import net.momirealms.craftengine.core.util.Key;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SeasonGrowthTest {
    private static final String PATH = "blocks.demo:onions.behaviors[1]";

    private static SeasonGrowth parse(Object options) {
        return SeasonGrowth.parse(ConfigSection.of(PATH, Map.of("season-multipliers", options)), 0.25f);
    }

    private static SeasonGrowth soils(Object options) {
        return SeasonGrowth.parse(ConfigSection.of(PATH, Map.of("soil-multipliers", options)), 0.25f);
    }

    @Test
    void soilRulesAreOptionalAndWorkWithoutACalendar() {
        assertTrue(parse(Map.of("summer", 2)).soilMultipliers().isEmpty());
        assertTrue(soils(Map.of()).soilMultipliers().isEmpty());
        BehaviorArgRecorder.begin();
        try {
            var options = new LinkedHashMap<>(Map.of("farm:dry_pot", "0", "farm:wet_pot", "1.5"));
            var crop = SeasonGrowth.parse(ConfigSection.of(PATH, Map.of("soil_multipliers", options)), 0.25f);
            options.clear();
            assertTrue(crop.rates().isEmpty());
            assertEquals(0, crop.withSoil(crop.rate(null), Key.of("farm:dry_pot")));
            assertEquals(0.375, crop.withSoil(crop.rate(null), Key.of("farm:wet_pot")));
            assertEquals(0.25, crop.withSoil(crop.rate(null), Key.of("other:wet_pot")));
            assertEquals(0.25, crop.withSoil(crop.rate(null), null));
            assertThrows(UnsupportedOperationException.class, () -> crop.soilMultipliers().clear());
        } finally {
            var keys = BehaviorArgRecorder.end();
            assertTrue(keys.contains("soil_multipliers.*"));
            assertTrue(keys.contains("soil-multipliers.*"));
        }
    }

    @Test
    void soilScalesNaturalProgressWithoutRevivingAPausedSeason() {
        var wet = Key.of("farm:pot/wet-fast");
        var crop = SeasonGrowth.parse(ConfigSection.of(PATH, Map.of(
                "season-multipliers", Map.of("winter", 0, "summer", 2),
                "soil-multipliers", Map.of("farm:pot/wet-fast", 3))), 0.25f);
        assertEquals(0, crop.withSoil(crop.rate("WINTER"), wet));
        assertEquals(0.75, crop.withSoil(crop.rate("SPRING"), wet));
        assertEquals(0.5, crop.withSoil(crop.rate("SUMMER"), Key.of("farm:pot/unknown")));
        double summer = crop.withSoil(crop.rate("SUMMER"), wet);
        assertEquals(1.5, summer);
        assertEquals(3, SeasonGrowth.nextAge(2, 3, summer, 0.25));
    }

    @Test
    void soilRequiresASectionOfExplicitCustomBlockIdsAndFiniteNonNegativeFactors() {
        for (Object id : List.of("", "dry", "farm:", "Farm:dry", "#farm:pot", "farm:wet[age=0]",
                "minecraft:farmland", "farm:dry:pot", 42)) {
            var error = assertThrows(KnownResourceException.class, () -> soils(Map.of(id, 1)));
            assertEquals(PATH + ".soil-multipliers." + id, error.node());
            assertEquals(ConfigConstants.PARSE_IDENTIFIER_FAILED, error.translationKey());
        }
        for (Object value : List.of(-1, "NaN", Double.POSITIVE_INFINITY, true, "bad", Map.of())) {
            var error = assertThrows(KnownResourceException.class, () -> soils(Map.of("farm:wet", value)));
            assertEquals(PATH + ".soil-multipliers.farm:wet", error.node());
        }
        assertEquals(PATH + ".soil-multipliers", assertThrows(KnownResourceException.class,
                () -> soils(List.of("farm:wet"))).node());
        var duplicate = ConfigSection.of(PATH, Map.of("soil_multipliers", Map.of(), "soil-multipliers", Map.of()));
        assertEquals(PATH + ".soil-multipliers", assertThrows(KnownResourceException.class,
                () -> SeasonGrowth.parse(duplicate, 1)).node());
    }

    @Test
    void combinedRatesAreCheckedForOverflowIncludingCalendarFallback() {
        for (double season : List.of(0.0, 2.0)) {
            var section = ConfigSection.of(PATH, Map.of("season-multipliers", Map.of("summer", season),
                    "soil-multipliers", Map.of("farm:wet", Double.MAX_VALUE)));
            var error = assertThrows(KnownResourceException.class,
                    () -> SeasonGrowth.parse(section, season == 0 ? 2 : 1));
            assertEquals(PATH + ".soil-multipliers.farm:wet", error.node());
            assertEquals(ConfigConstants.PARSE_DOUBLE_FAILED, error.translationKey());
        }
    }

    @Test
    void seasonsAreLocalToOneCropAndMissingSeasonsUseBaseSpeed() {
        var crop = parse(Map.of("spring", 0, "summer", 2, "autumn", "0.5"));
        assertEquals(0, crop.rate("SPRING"));
        assertEquals(0.5, crop.rate("SUMMER"));
        assertEquals(0.125, crop.rate("FALL"));
        assertEquals(0.25, crop.rate("WINTER"));
        assertEquals(0.25, crop.rate(null));
        assertEquals(0.25, crop.rate("RESTORE"));
        assertEquals(0.25, SeasonGrowth.parse(ConfigSection.ofRoot(Map.of()), 0.25f).rate("SPRING"));
    }

    @Test
    void underscoreAndFallAliasesAndNestedDiagnostics() {
        BehaviorArgRecorder.begin();
        try {
            var section = ConfigSection.of(PATH, Map.of("season_multipliers", Map.of("fall", 5)));
            assertEquals(1.25, SeasonGrowth.parse(section, 0.25f).rate("FALL"));
        } finally {
            var keys = BehaviorArgRecorder.end();
            assertTrue(keys.contains("season_multipliers.*"));
            assertTrue(keys.contains("season-multipliers.*"));
        }
    }

    @Test
    void invalidOrAmbiguousValuesFailAtTheirConfigurationPath() {
        for (Object value : List.of(-1, Double.NaN, Double.POSITIVE_INFINITY, "wrong", false, Map.of())) {
            var error = assertThrows(KnownResourceException.class, () -> parse(Map.of("winter", value)));
            assertEquals(PATH + ".season-multipliers.winter", error.node());
            assertEquals(value.equals(-1) ? "number.no_less_than" : ConfigConstants.PARSE_DOUBLE_FAILED,
                    error.translationKey());
        }
        var unknown = assertThrows(KnownResourceException.class, () -> parse(Map.of("sping", 2)));
        assertEquals(PATH + ".season-multipliers.sping", unknown.node());
        assertEquals(ConfigConstants.PARSE_ENUM_FAILED, unknown.translationKey());
        var scalar = assertThrows(KnownResourceException.class, () -> parse("winter"));
        assertEquals(PATH + ".season-multipliers", scalar.node());
        assertEquals(ConfigConstants.PARSE_SECTION_FAILED, scalar.translationKey());
        var aliases = new LinkedHashMap<String, Integer>();
        aliases.put("fall", 0);
        aliases.put("autumn", 2);
        var repeated = assertThrows(KnownResourceException.class, () -> parse(aliases));
        assertEquals(PATH + ".season-multipliers.autumn", repeated.node());
        assertEquals(ConfigConstants.PARSE_SECTION_FAILED, repeated.translationKey());
        for (float speed : new float[]{-1, Float.NaN, Float.POSITIVE_INFINITY}) {
            var error = assertThrows(KnownResourceException.class,
                    () -> SeasonGrowth.parse(ConfigSection.of(PATH, Map.of()), speed));
            assertEquals(PATH + ".grow-speed", error.node());
            assertEquals(speed < 0 ? "number.no_less_than" : ConfigConstants.PARSE_DOUBLE_FAILED,
                    error.translationKey());
        }
        var duplicate = ConfigSection.of(PATH, Map.of("season_multipliers", Map.of(), "season-multipliers", Map.of()));
        var conflict = assertThrows(KnownResourceException.class, () -> SeasonGrowth.parse(duplicate, 1));
        assertEquals(PATH + ".season-multipliers", conflict.node());
        assertEquals(ConfigConstants.PARSE_SECTION_FAILED, conflict.translationKey());
    }

    @Test
    void wholeStagesAndFractionalRollAreBoundedByTheFinalAge() {
        assertEquals(1, SeasonGrowth.nextAge(1, 3, 0, 0));
        assertEquals(2, SeasonGrowth.nextAge(1, 3, 0.25, 0.2499));
        assertEquals(1, SeasonGrowth.nextAge(1, 3, 0.25, 0.25));
        assertEquals(2, SeasonGrowth.nextAge(0, 3, 1.25, 0.01));
        assertEquals(1, SeasonGrowth.nextAge(0, 3, 1.25, 0.7));
        assertEquals(3, SeasonGrowth.nextAge(2, 3, 2, 0.9));
        assertEquals(3, SeasonGrowth.nextAge(3, 3, 1, 0));
        assertEquals(3, SeasonGrowth.nextAge(1, 3, Double.MAX_VALUE, 0));
    }

    @Test
    void bothNativeDispatchInterfacesRemainAvailable() {
        assertTrue(BonemealableBlock.class.isAssignableFrom(SeasonCropBehavior.class));
        assertTrue(RandomTickBlock.class.isAssignableFrom(SeasonCropBehavior.class));
    }
}
