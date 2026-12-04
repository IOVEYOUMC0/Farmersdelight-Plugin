package com.huidu.farmersdelight.resource;

import com.huidu.farmersdelight.api.config.ConfigFileUpdater;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PumpkinSlicePackMigrationTest {
    @TempDir Path folder;

    @Test
    void removesOnlyTheOldDefaultDuplicateFromInstalledPacks() throws Exception {
        Path source = Path.of("src/main/resources/craftengine/farmersdelight/configuration/items.yml");
        var bundled = ConfigFileUpdater.readYamlFile(source);
        Path installed = folder.resolve("items.yml");
        String updated = Files.readString(source).replace("\r\n", "\n");
        String slice = "  farmersdelight:pumpkin_pie_slice:\n";
        String template = "    template: farmersdelight:pie_slice_template\n";
        String duplicate = """
                    events:
                      - on: consume
                        functions:
                          - type: potion_effect
                            potion-effect: minecraft:speed
                            duration: 600
                            amplifier: 0
                            particles: false
                """;
        String oldPack = updated.replace(slice + template, slice + template + duplicate);
        Files.writeString(installed, oldPack);
        assertEquals(1, ResourceInstaller.removeDuplicatePumpkinSliceEffect(installed, bundled));
        assertFalse(ConfigFileUpdater.readYamlFile(installed).isSet("items.farmersdelight:pumpkin_pie_slice.events"));
        assertEquals(updated, Files.readString(installed));
        assertEquals(0, ResourceInstaller.removeDuplicatePumpkinSliceEffect(installed, bundled));

        String customized = oldPack.replace(slice + template + duplicate,
                slice + template + duplicate.replace("duration: 600", "duration: 900"));
        assertTrue(customized.contains("duration: 900"));
        Files.writeString(installed, customized);
        assertEquals(0, ResourceInstaller.removeDuplicatePumpkinSliceEffect(installed, bundled));
        assertEquals(customized, Files.readString(installed));
    }
}
