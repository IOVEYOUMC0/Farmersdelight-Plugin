package com.huidu.farmersdelight.block.behavior;

import com.huidu.farmersdelight.api.config.BehaviorArgRecorder;
import net.momirealms.craftengine.core.block.behavior.BonemealableBlock;
import net.momirealms.craftengine.core.block.behavior.RandomTickBlock;
import net.momirealms.craftengine.core.plugin.config.ConfigConstants;
import net.momirealms.craftengine.core.plugin.config.ConfigSection;
import net.momirealms.craftengine.core.plugin.config.KnownResourceException;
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
