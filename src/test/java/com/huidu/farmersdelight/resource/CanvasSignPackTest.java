package com.huidu.farmersdelight.resource;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huidu.farmersdelight.api.config.ConfigFileUpdater;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CanvasSignPackTest {
    private static final Path BASE = Path.of("src/main/resources/craftengine/farmersdelight");
    private static final Path SIGNS = BASE.resolve("subpacks/canvas_signs");
    @TempDir Path folder;

    private static final String ROOT = "craftengine/farmersdelight/";
    private static final String SUBPACK = "subpacks/canvas_signs/";
    private static final String SWITCH = "subpacks.canvas_signs";
    private static final ResourceInstaller.Bundle BUNDLE = new ResourceInstaller.Bundle(List.of(
            ROOT + "pack.yml", ROOT + "configuration/blocks.yml", ROOT + SUBPACK + "configuration/signs.yml",
            ROOT + SUBPACK + "configuration/recipes.yml"), path -> CanvasSignPackTest.class.getResourceAsStream("/" + path), false);

    private int install(boolean supported, int capacity) throws IOException {
        return ResourceInstaller.releaseResources(folder.resolve("pack"), folder.resolve("FD"), BUNDLE, root -> {
            assertTrue(Files.isRegularFile(root.resolve(SUBPACK + "configuration/signs.yml")));
            return assertDoesNotThrow(() -> CanvasSignPack.initialize(root.resolve("pack.yml"), () -> supported,
                    () -> capacity, folder.resolve("cache.json")));
        });
    }

    private void restart(int expectedCopies) throws IOException {
        assertEquals(expectedCopies, ResourceInstaller.releaseResources(folder.resolve("pack"), folder.resolve("FD"),
                BUNDLE, root -> fail("An installed subpack must never re-evaluate CE or the switch")));
    }

    @Test
    void newInstallEnablesSignsOnceAndLeavesManualChangesAlone() throws Exception {
        assertEquals(5, install(true, 2553));
        Path file = folder.resolve("pack/pack.yml");
        assertTrue(ConfigFileUpdater.readYamlFile(file).getBoolean(SWITCH));
        String installed = Files.readString(file);
        assertEquals(0, install(false, 0));
        assertEquals(0, install(true, 2000));
        assertEquals(installed, Files.readString(file));
        String disabled = "enable: true\nsubpacks:\n  canvas_signs: false # keep\n";
        Files.writeString(file, disabled);
        restart(0);
        assertEquals(disabled, Files.readString(file));
        Files.writeString(file, "enable: true\n");
        restart(0);
        assertEquals("enable: true\n", Files.readString(file));
    }

    @Test
    void installsOnLegacyBaseAndDoesNotEnableAfterCapacityIncreases() throws Exception {
        Path file = Files.copy(BASE.resolve("pack.yml"), Files.createDirectory(folder.resolve("pack")).resolve("pack.yml"));
        assertEquals(4, install(true, 2552));
        assertEquals(false, ConfigFileUpdater.readYamlFile(file).get(SWITCH));
        String installed = Files.readString(file);
        assertEquals(0, install(true, 8000));
        assertEquals(installed, Files.readString(file));
    }

    @Test
    void oldBaseWithAManualSwitchReceivesTheCompleteOriginalSubpackOnlyOnce() throws Exception {
        Path root = Files.createDirectory(folder.resolve("pack"));
        String text = "enable: true\nsubpacks:\n  canvas_signs: true # local\n";
        Path file = Files.writeString(root.resolve("pack.yml"), text);
        try (var files = Files.walk(SIGNS)) {
            var entries = files.filter(Files::isRegularFile)
                    .map(path -> ROOT + BASE.relativize(path).toString().replace('\\', '/')).toList();
            var paths = new java.util.ArrayList<>(entries);
            paths.add(ROOT + "pack.yml");
            var bundle = new ResourceInstaller.Bundle(paths, BUNDLE.open(), false);
            assertEquals(95, entries.size());
            assertEquals(entries.size(), ResourceInstaller.releaseResources(root, folder.resolve("FD"), bundle,
                    dir -> assertDoesNotThrow(() -> CanvasSignPack.initialize(dir.resolve("pack.yml"), () -> false,
                            () -> fail("capacity"), folder.resolve("cache.json")))));
            for (String entry : entries) {
                String relative = entry.substring(ROOT.length());
                assertEquals(-1L, Files.mismatch(BASE.resolve(relative), root.resolve(relative)), relative);
            }
            assertEquals(text, Files.readString(file));
            Path icon = root.resolve(SUBPACK + "resourcepack/assets/farmersdelight/textures/item/canvas_sign.png");
            Files.delete(icon);
            assertEquals(0, ResourceInstaller.releaseResources(root, folder.resolve("FD"), bundle,
                    dir -> fail("The switch belongs to the operator")));
            assertFalse(Files.exists(icon));
        }
    }

    @Test
    void unsupportedCeDefaultsToFalseAndUpgradingDoesNotChangeIt() throws Exception {
        Files.writeString(folder.resolve("cache.json"), "broken");
        assertEquals(5, install(false, 8000));
        Path file = folder.resolve("pack/pack.yml");
        assertEquals(false, ConfigFileUpdater.readYamlFile(file).get(SWITCH));
        assertEquals(0, install(true, 8000));
        assertEquals(false, ConfigFileUpdater.readYamlFile(file).get(SWITCH));
    }

    @Test
    void leavesDeletedAndEditedSignFilesAloneWhileCompletingBaseResources() throws Exception {
        install(true, 8000);
        Path root = folder.resolve("pack");
        Path signs = root.resolve(SUBPACK);
        Path edited = Files.writeString(signs.resolve("configuration/signs.yml"), "# local\n");
        Path deleted = signs.resolve("configuration/recipes.yml");
        Files.delete(deleted);
        Files.delete(root.resolve("configuration/blocks.yml"));
        restart(1);
        assertTrue(Files.isRegularFile(root.resolve("configuration/blocks.yml")));
        assertEquals("# local\n", Files.readString(edited));
        assertFalse(Files.exists(deleted));
        Files.move(signs, folder.resolve("removed"));
        Files.writeString(root.resolve("pack.yml"), "enable: true\n");
        restart(0);
        assertFalse(Files.exists(signs));
        assertEquals("enable: true\n", Files.readString(root.resolve("pack.yml")));
    }

    @Test
    void treatsPreexistingSubpackEvenAnEmptyOneAsOperatorManaged() throws Exception {
        Path signs = Files.createDirectories(folder.resolve("pack").resolve(SUBPACK));
        Path file = Files.writeString(folder.resolve("pack/pack.yml"), "enable: true\n");
        restart(1);
        assertEquals("enable: true\n", Files.readString(file));
        Files.delete(signs);
        restart(0);
        assertFalse(Files.exists(signs));
    }

    @Test
    void interruptedCopyLeavesNoPartialSubpackOrSwitchAndCanRetry() throws Exception {
        var incomplete = new ResourceInstaller.Bundle(BUNDLE.paths(), path -> path.endsWith("recipes.yml") ? null
                : BUNDLE.open().apply(path), false);
        assertThrows(IOException.class, () -> ResourceInstaller.releaseResources(folder.resolve("pack"), folder.resolve("FD"),
                incomplete, root -> fail("Cannot enable an incomplete subpack")));
        assertFalse(Files.exists(folder.resolve("pack").resolve(SUBPACK)));
        assertEquals(3, install(true, 8000));
        assertTrue(ConfigFileUpdater.readYamlFile(folder.resolve("pack/pack.yml")).getBoolean(SWITCH));
    }

    @Test
    void preservesEveryExistingSwitchAndDisabledBaseBeforeProbingCe() throws Exception {
        Path cache = Files.writeString(folder.resolve("cache.json"), "broken");
        for (String value : List.of("true", "false", "'on'", "'off'", "'Yes'", "'No'", "1", "0", "'1'", "'0'")) {
            String text = "enable: true\nsubpacks:\n  canvas_signs: " + value + " # keep\n";
            Path file = Files.writeString(folder.resolve("pack.yml"), text);
            assertEquals(0, CanvasSignPack.initialize(file, () -> fail("CE probe"), () -> fail("capacity"), cache));
            assertEquals(text, Files.readString(file));
        }
        for (String text : List.of("enable: false\n", "enable: 'false'\n", "subpacks: {canvas_signs: false, other: true}\n")) {
            Path file = Files.writeString(folder.resolve("pack.yml"), text);
            assertEquals(0, CanvasSignPack.initialize(file, () -> fail("CE probe"), () -> fail("capacity"), cache));
            assertEquals(text, Files.readString(file));
        }
    }

    @Test
    void preservesOtherSubpacksCommentsAndLineEndings() throws Exception {
        String text = "# owner\r\nenable: 'on'\r\nsubpacks:\r\n  custom: true # local\r\nversion: 1.2\r\n";
        Path file = Files.writeString(folder.resolve("pack.yml"), text);
        assertEquals(1, CanvasSignPack.initialize(file, () -> true, () -> 8000, folder.resolve("cache.json")));
        String installed = Files.readString(file);
        assertTrue(installed.contains("  canvas_signs: true\r\n"));
        assertEquals(text, installed.replace("  canvas_signs: true\r\n", ""));
    }

    @Test
    void accountsForExistingAndRetiredIdsWithoutCountingSignsTwice() throws Exception {
        Path cache = folder.resolve("cache.json");
        var ids = new JsonObject();
        for (int i = 0; i < 651; i++) ids.addProperty("farmersdelight:crop[age=" + i + "]", i);
        ids.addProperty("other:canvas_sign[rotation=0]", 651);
        ids.addProperty("farmersdelight:custom_canvas_sign[rotation=0,waterlogged=false]", 652);
        ids.addProperty("farmersdelight:canvas_sign[rotation=16,waterlogged=false]", 653);
        ids.addProperty("farmersdelight:hanging_canvas_sign[rotation=1,waterlogged=true]", 654);
        for (var row : ConfigFileUpdater.readYamlFile(SIGNS.resolve("configuration/signs.yml"))
                .getMapList("config_factory#canvas_signs.instances")) {
            for (boolean wet : List.of(true, false)) {
                String suffix = ",waterlogged=" + wet + "]";
                for (String facing : List.of("north", "south", "east", "west")) {
                    for (String kind : List.of("wall", "wall_hanging")) {
                        ids.addProperty("farmersdelight:" + row.get(kind) + "[facing=" + facing + suffix, ids.size());
                    }
                }
                for (int i = 0; i < 16; i++) {
                    String rotation = "rotation=" + i + suffix;
                    ids.addProperty("farmersdelight:" + row.get("board") + "[" + rotation, ids.size());
                    for (boolean attached : List.of(true, false)) {
                        ids.addProperty("farmersdelight:" + row.get("hanging") + "[attached=" + attached + "," + rotation,
                                ids.size());
                    }
                }
            }
        }
        assertEquals(655 + 1904, ids.size());
        Files.writeString(cache, ids.toString());
        assertEquals(ids.size(), CanvasSignPack.requiredStates(cache));
        assertEquals(ids.toString(), Files.readString(cache));
    }

    @Test
    void refusesInvalidCacheAndUnsupportedYamlWithoutChangingThePack() throws Exception {
        Path file = Files.writeString(folder.resolve("pack.yml"), "enable: true\n");
        Path cache = Files.writeString(folder.resolve("cache.json"), "{\"fd:bad\":{}}");
        assertThrows(IOException.class, () -> CanvasSignPack.initialize(file, () -> true, () -> 8000, cache));
        assertEquals("enable: true\n", Files.readString(file));
        Files.writeString(cache, "{}");
        for (String text : List.of("enable: [\n", "subpacks: {custom: true}\n", "subpacks: invalid\n")) {
            Files.writeString(file, text);
            var failure = assertThrows(IOException.class, () -> CanvasSignPack.initialize(file, () -> true, () -> 8000, cache));
            assertTrue(failure.getMessage().contains("pack.yml"));
            assertEquals(text, Files.readString(file));
        }
    }

    @Test
    void allMountsHaveNamesAndEachDyeHasBothIconsAndBothAtlases() throws Exception {
        var signs = ConfigFileUpdater.readYamlFile(SIGNS.resolve("configuration/signs.yml"));
        var recipes = ConfigFileUpdater.readYamlFile(SIGNS.resolve("configuration/recipes.yml"));
        var assets = SIGNS.resolve("resourcepack/assets");
        var textures = assets.resolve("farmersdelight/textures");
        var ids = new HashSet<String>();
        var colors = new HashSet<>(Set.of(""));
        for (var row : recipes.getMapList("config_factory#canvas_dyes.instances")) {
            assertTrue(colors.add(row.get("dye") + "_"));
        }
        assertEquals(17, colors.size());
        for (var row : signs.getMapList("config_factory#canvas_signs.instances")) {
            String prefix = row.get("board").toString().replace("canvas_sign", "");
            assertTrue(colors.remove(prefix));
            assertEquals(prefix + "canvas_wall_sign", row.get("wall"));
            assertEquals(prefix + "hanging_canvas_sign", row.get("hanging"));
            assertEquals(prefix + "wall_hanging_canvas_sign", row.get("wall_hanging"));
            for (Object id : row.values()) assertTrue(ids.add("block.farmersdelight." + id));
            for (String kind : List.of("board", "hanging")) {
                assertTrue(Files.isRegularFile(textures.resolve("item/" + row.get(kind) + ".png")));
                assertTrue(Files.isRegularFile(textures.resolve("block/" + row.get(kind) + ".png")));
            }
        }
        assertTrue(colors.isEmpty());
        assertEquals(68, ids.size());
        assertEquals("block", signs.getString("templates.farmersdelight:canvas/block.settings.push_reaction"));
        assertFalse(Files.exists(assets.resolve("farmersdelight/lang")));
        try (var files = Files.list(BASE.resolve("resourcepack/assets/farmersdelight/lang"))) {
            for (Path locale : files.filter(f -> f.toString().endsWith(".json")).toList()) {
                Path names = assets.resolve("farmersdelight_signs/lang").resolve(locale.getFileName());
                assertEquals(ids, JsonParser.parseString(Files.readString(names)).getAsJsonObject().keySet(), names.toString());
            }
        }
    }

    @Test
    void texturesMatchTheOriginalFarmersDelightPngs() throws Exception {
        // vectorwing/FarmersDelight 44d06e4d, sorted pack-relative names, NUL, original PNG bytes.
        Path textures = SIGNS.resolve("resourcepack/assets/farmersdelight/textures");
        var digest = MessageDigest.getInstance("SHA-256");
        try (var files = Files.walk(textures)) {
            var names = files.filter(Files::isRegularFile)
                    .map(path -> textures.relativize(path).toString().replace('\\', '/')).sorted().toList();
            assertEquals(68, names.size());
            for (String name : names) {
                digest.update(name.getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
                digest.update(Files.readAllBytes(textures.resolve(name)));
            }
        }
        assertEquals("8f29300d34f56f4bd7f752fc1f712f9bb5e1a98af44493ab1549d77ccd276693",
                HexFormat.of().formatHex(digest.digest()));
    }

    @Test
    void boardSurfacesSitBetweenTheVanillaCarrierAndTheText() throws Exception {
        var models = SIGNS.resolve("resourcepack/assets/farmersdelight/models/block/canvas_sign");
        for (String mount : List.of("standing", "wall", "hanging", "hanging_attached", "wall_hanging")) {
            var model = JsonParser.parseString(Files.readString(models.resolve(mount + ".json"))).getAsJsonObject();
            var board = model.getAsJsonArray("elements").get(0).getAsJsonObject();
            double center = mount.equals("wall") ? 1 : 8;
            boolean hanging = mount.contains("hanging");
            double carrier = hanging ? 1 : 2.0 / 3;
            double text = hanging ? 1.168 : 0.746667;
            for (double depth : List.of(center - board.getAsJsonArray("from").get(2).getAsDouble(),
                    board.getAsJsonArray("to").get(2).getAsDouble() - center)) {
                assertTrue(depth > carrier + 0.01 && depth < text - 0.01, mount);
            }
        }
    }

    @Test
    void displaysUseTheMatchingAtlasAndCanvasSide() throws Exception {
        var config = ConfigFileUpdater.readYamlFile(SIGNS.resolve("configuration/signs.yml"));
        assertEquals("farmersdelight:block/${source}",
                config.getString("templates.farmersdelight:canvas/display.model.generation.textures.canvas"));
        var models = SIGNS.resolve("resourcepack/assets/farmersdelight/models/block/canvas_sign");
        for (String mount : List.of("standing", "wall", "hanging", "hanging_attached", "wall_hanging")) {
            boolean hanging = mount.contains("hanging");
            String item = "config_factory#canvas_signs.blueprint.items.farmersdelight:${board}_" + mount;
            assertEquals(hanging ? "${hanging}" : "${board}", config.getString(item + ".arguments.source"), mount);
            var model = JsonParser.parseString(Files.readString(models.resolve(mount + ".json"))).getAsJsonObject();
            var parts = model.getAsJsonArray("elements");
            var board = parts.get(0).getAsJsonObject().getAsJsonObject("faces");
            assertEquals(JsonParser.parseString(hanging ? "[0.5,7,4,12]" : "[0.5,1,6.5,7]"),
                    board.getAsJsonObject("south").get("uv"), mount);
            assertEquals(JsonParser.parseString(hanging ? "[4.5,7,8,12]" : "[7,1,13,7]"),
                    board.getAsJsonObject("north").get("uv"), mount);
            for (var part : parts) {
                for (var face : part.getAsJsonObject().getAsJsonObject("faces").entrySet()) {
                    assertEquals("#canvas", face.getValue().getAsJsonObject().get("texture").getAsString(), mount);
                }
            }
        }
    }
}
