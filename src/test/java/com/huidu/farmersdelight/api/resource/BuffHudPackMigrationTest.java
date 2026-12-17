package com.huidu.farmersdelight.api.resource;

import com.huidu.farmersdelight.util.yaml.YamlFileTransaction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BuffHudPackMigrationTest {
    private static final String PREFIX = "craftengine/demo/";
    private static final String TEXTURES = "resourcepack/assets/demo/textures/font/";
    private static final String LEGACY = """
            # 🍲 icons
            images:
              'demo:buff_hud_a':
                file: demo:font/buff_hud/a.png # keep
                height: 13
                ascent: 10
                font: demo:buff_icons
              "demo:buff_hud_b":
                file: demo:font/buff_hud/b.png
                height: 13
                ascent: 10
                font: demo:buff_icons
            """;
    private static final String CURRENT = LEGACY.replace("buff_hud/", "buff_effect/")
            .replace("height: 13", "height: 9").replace("ascent: 10", "ascent: 9")
            .replace("demo:buff_icons", "demo:buff_icons_9");

    @TempDir Path temp;

    private Path root() {
        return temp.resolve("CraftEngine/resources/demo");
    }

    private Path config() {
        return root().resolve("configuration/buff_hud.yml");
    }

    private void install(String text) throws IOException {
        Files.createDirectories(config().getParent());
        Files.writeString(config(), text);
        Files.createDirectories(root().resolve(TEXTURES + "buff_hud"));
        for (String icon : List.of("a", "b")) {
            Files.writeString(root().resolve(TEXTURES + "buff_hud/" + icon + ".png"), icon);
        }
    }

    private Path pack(boolean optIn) throws Exception {
        Path jar = temp.resolve("demo.jar");
        try (var zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            add(zip, PREFIX + "configuration/buff_hud.yml", CURRENT);
            StringBuilder hashes = new StringBuilder();
            for (String icon : List.of("a", "b")) {
                byte[] digest = MessageDigest.getInstance("SHA-256").digest(icon.getBytes(StandardCharsets.UTF_8));
                hashes.append(icon).append('=').append(HexFormat.of().formatHex(digest)).append('\n');
                add(zip, PREFIX + TEXTURES + "buff_effect/" + icon + ".png", "new-" + icon);
            }
            if (optIn) add(zip, "META-INF/farmersdelight/buff-hud/demo.properties", hashes.toString());
        }
        return jar;
    }

    private static void add(ZipOutputStream zip, String path, String text) throws IOException {
        zip.putNextEntry(new ZipEntry(path));
        zip.write(text.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private List<Path> backups() throws IOException {
        try (var files = Files.list(config().getParent())) {
            return files.filter(p -> p.toString().endsWith(".bak")).toList();
        }
    }

    @Test
    void migratesOnlyFactoryEntriesPreservingCommentsQuotesLineEndingsAndCustomKeys() throws Exception {
        String custom = "  demo:added: {file: my:art.png}\n";
        String source = (LEGACY.replace("b.png", "mine.png") + custom).replace("\n", "\r\n");
        install(source);
        Path jar = pack(true);
        assertEquals(3, CraftEngineResources.release(jar, temp, "demo", true));
        String expected = CURRENT.substring(0, CURRENT.indexOf("  \"demo:buff_hud_b\"")).replace("\n", "\r\n")
                + source.substring(source.indexOf("  \"demo:buff_hud_b\""));
        assertEquals(expected, Files.readString(config()));
        assertEquals(0, CraftEngineResources.release(jar, temp, "demo", true));
        assertEquals(1, backups().size());
        assertEquals(source, Files.readString(backups().getFirst()));
    }

    @Test
    void protectsCustomPixelsAtBothPathsAndDoesNotReviveMissingMappings() throws Exception {
        install(LEGACY);
        Files.writeString(root().resolve(TEXTURES + "buff_hud/a.png"), "custom");
        Files.createDirectories(root().resolve(TEXTURES + "buff_effect"));
        Files.writeString(root().resolve(TEXTURES + "buff_effect/b.png"), "custom");
        Path jar = pack(true);
        assertEquals(1, CraftEngineResources.release(jar, temp, "demo", true));
        assertEquals(LEGACY, Files.readString(config()));
        assertEquals("custom", Files.readString(root().resolve(TEXTURES + "buff_effect/b.png")));
        Files.delete(root().resolve(TEXTURES + "buff_hud/a.png"));
        String partial = LEGACY.substring(0, LEGACY.indexOf("  \"demo:buff_hud_b\""));
        Files.writeString(config(), partial);
        assertEquals(0, CraftEngineResources.release(jar, temp, "demo", true));
        assertEquals(partial, Files.readString(config()));
        assertTrue(backups().isEmpty());
    }

    @Test
    void requiresBothPackOptInAndCompletion() throws Exception {
        install(LEGACY);
        assertEquals(0, CraftEngineResources.release(pack(true), temp, "demo", false));
        assertEquals(2, CraftEngineResources.release(pack(false), temp, "demo", true));
        assertEquals(LEGACY, Files.readString(config()));
        assertTrue(backups().isEmpty());
    }

    @Test
    void rejectsDuplicateKeysAndStaleReadsBeforeOverwriting() throws Exception {
        String duplicate = LEGACY + LEGACY.substring(LEGACY.indexOf("  \"demo:buff_hud_b\""));
        install(duplicate);
        Path jar = pack(true);
        assertThrows(IOException.class, () -> CraftEngineResources.release(jar, temp, "demo", true));
        assertThrows(IOException.class, () -> YamlFileTransaction.replaceWithBackup(config(), LEGACY, CURRENT));
        assertEquals(duplicate, Files.readString(config()));
        assertTrue(backups().isEmpty());
    }

    @Test
    void migratesBothIconsOnlyOnceAndDoesNotBackUpCleanInstalls() throws Exception {
        Path jar = pack(true);
        assertEquals(3, CraftEngineResources.release(jar, temp, "demo", true));
        assertTrue(backups().isEmpty());
        install(LEGACY);
        assertEquals(1, CraftEngineResources.release(jar, temp, "demo", true));
        assertEquals(CURRENT, Files.readString(config()));
        assertEquals(0, CraftEngineResources.release(jar, temp, "demo", true));
        assertEquals(1, backups().size());
    }
}
