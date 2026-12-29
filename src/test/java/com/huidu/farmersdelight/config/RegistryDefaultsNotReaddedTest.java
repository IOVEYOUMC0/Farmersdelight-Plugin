package com.huidu.farmersdelight.config;

import com.huidu.farmersdelight.api.config.ConfigFileUpdater;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The straw and container-return tables are registry sections: their defaults ship in the bundled YAML, and an
 * entry the operator removed must not come back from a code-side default table.
 */
class RegistryDefaultsNotReaddedTest {

    @Test
    void bundledStrawKeysSurvivePaperParsingAndRemovedRulesStayRemoved() throws Exception {
        var file = Path.of("src/main/resources/drops.yml");
        var bundled = ConfigFileUpdater.readYamlFile(file);
        var fresh = new StrawDropConfig();
        fresh.loadFromConfig(bundled.getConfigurationSection("straw"));
        for (String rule : List.of("short_grass", "tall_grass", "mature_wheat", "mature_rice")) {
            assertTrue(fresh.hasRule(rule), rule);
        }

        var edited = ConfigFileUpdater.readYamlFile(file);
        edited.set("straw.mature_rice", null);
        edited.createSection("straw.sugar_cane");
        var reopened = new YamlConfiguration();
        reopened.loadFromString(edited.saveToString());
        assertEquals(0, ConfigFileUpdater.copyMissingKeys(bundled, reopened, List.of("straw")));
        var upgraded = new StrawDropConfig();
        upgraded.loadFromConfig(reopened.getConfigurationSection("straw"));
        assertTrue(upgraded.hasRule("short_grass"));
        assertTrue(upgraded.hasRule("sugar_cane"));
        assertFalse(upgraded.hasRule("mature_rice"));
    }

    @Test
    void paperIgnoresBlankValuesAndAnUpgradeDoesNotGuessWhichRulesToRestore() throws Exception {
        var old = new YamlConfiguration();
        old.loadFromString("straw:\n  short_grass:\n  tall_grass: {}\n");
        var bundled = ConfigFileUpdater.readYamlFile(Path.of("src/main/resources/drops.yml"));
        assertEquals(0, ConfigFileUpdater.copyMissingKeys(bundled, old, List.of("straw")));
        var rules = new StrawDropConfig();
        rules.loadFromConfig(old.getConfigurationSection("straw"));
        assertFalse(rules.hasRule("short_grass"));
        assertTrue(rules.hasRule("tall_grass"));
        assertFalse(rules.hasRule("mature_wheat"));
    }

    @Test
    void emptiedStrawSectionHasNoRules() {
        StrawDropConfig config = new StrawDropConfig();
        config.loadFromConfig(new YamlConfiguration().createSection("straw"));

        assertFalse(config.hasRule("short_grass"), "an emptied straw section must stay empty");
    }

    @Test
    void missingStrawSectionHasNoRules() {
        StrawDropConfig config = new StrawDropConfig();
        config.loadFromConfig(null);

        assertFalse(config.hasRule("short_grass"), "no section means no rules, not the bundled defaults");
    }

    @Test
    void listedStrawKeyIsRecognisedRegardlessOfCase() {
        StrawDropConfig config = new StrawDropConfig();
        ConfigurationSection section = new YamlConfiguration().createSection("straw");
        section.createSection("Short_Grass");
        config.loadFromConfig(section);

        assertTrue(config.hasRule("short_grass"), "a listed key enables the rule");
        assertFalse(config.hasRule("mature_rice"), "keys that are not listed stay disabled");
    }

    @Test
    void emptyContainerReturnSectionYieldsNoEntries() {
        ContainerReturnConfig config = new ContainerReturnConfig();
        config.loadFromConfig(new YamlConfiguration().createSection("container-returns"));

        assertTrue(config.getContainerReturnMap().isEmpty(),
                "an emptied container-returns section must stay empty");
    }

    @Test
    void missingContainerReturnSectionYieldsNoEntries() {
        ContainerReturnConfig config = new ContainerReturnConfig();
        config.loadFromConfig(null);

        assertTrue(config.getContainerReturnMap().isEmpty(),
                "no section means no return mapping, not the bundled default");
    }
}
