package com.huidu.farmersdelight.config;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** A first install has no operator values to preserve, so its merge must not announce that it kept them. */
class ConfigBootstrapNoticeTest {

    private static final Path SOURCE = Path.of("src", "main", "java", "com", "huidu", "farmersdelight", "config",
            "ConfigBootstrap.java");

    @Test
    void aFreshInstallSkipsThePreservedSettingsNotice() throws IOException {
        String source = Files.readString(SOURCE);
        int fresh = source.indexOf("if (!configExistedAtStartup)");
        assertTrue(fresh >= 0, "the merge has to distinguish a first install from an upgrade");
        int skipped = source.indexOf("return added;", fresh);
        int notice = source.indexOf("ConfigUpdateNotices.added(\"config.yml\"", fresh);
        assertTrue(skipped > fresh, "the fresh branch returns before any merge notice");
        assertTrue(notice < 0 || skipped < notice, "a first install never reaches the preserved-settings line");
        assertTrue(source.contains("plugin.config_keys_added_without_backup"),
                "an upgrade without a usable backup still reports the merge without claiming one");
    }
}
