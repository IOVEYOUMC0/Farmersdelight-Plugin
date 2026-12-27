package com.huidu.farmersdelight.i18n;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class LanguageUpgradeTest {
    @TempDir Path folder;

    @Test
    void keepsCustomTranslationAndOriginalBackupEvenWhenUpdatingOtherFactoryValues() throws Exception {
        for (String lang : new String[]{"en_us", "zh_cn"}) {
            Path target = folder.resolve(lang + ".yml");
            String original = """
                    # custom style
                    general:
                      prefix: "<dark_gray>» </dark_gray><gradient:gold:yellow><b>FarmersDelight</b></gradient> <gray>•</gray> "
                    command:
                      help_title: '<gold>My commands'
                      my_key: 'custom'
                    """;
            Files.writeString(target, original);
            YamlConfiguration defaults = new YamlConfiguration();
            defaults.loadFromString(Files.readString(Path.of("src/main/resources/lang/" + lang + ".yml")));
            var hashes = LanguageUpgrade.previousDefaults(lang);
            assertTrue(LanguageUpgrade.merge(target, defaults, hashes));
            var installed = YamlConfiguration.loadConfiguration(target.toFile());
            assertEquals(defaults.getString("general.prefix"), installed.getString("general.prefix"));
            assertEquals("<gold>My commands", installed.getString("command.help_title"));
            assertEquals("custom", installed.getString("command.my_key"));
            assertEquals(defaults.getString("command.version_title"), installed.getString("command.version_title"));
            assertFalse(LanguageUpgrade.merge(target, defaults, hashes));
            try (var files = Files.list(folder)) {
                var backups = files.filter(f -> f.getFileName().toString().startsWith(lang) && f.toString().endsWith(".bak")).toList();
                assertEquals(1, backups.size());
                assertEquals(original, Files.readString(backups.getFirst()));
            }
        }
    }

    @Test
    void updatesStockStatsUsageForDoctorAndKeepsCustomDescriptions() throws Exception {
        for (String lang : new String[]{"en_us", "zh_cn"}) {
            Path file = folder.resolve(lang + ".yml");
            boolean zh = lang.equals("zh_cn");
            String separator = zh ? "、" : ", ";
            Files.writeString(file, """
                    command:
                      help_stats: 'custom'
                      help_stats_usage: '<#FFF1CD>/fd stats [%s] <#A0A0A0>%s /fd stats details'
                      stats_usage_status: '{prefix}<#FFB55C>/fd stats [%s]'
                    """.formatted(String.join(separator, "details", "profile", "addon"), zh ? "例如" : "e.g.",
                    String.join(separator, "details", "addon", "profile")));
            var defaults = new YamlConfiguration();
            defaults.loadFromString(Files.readString(Path.of("src/main/resources/lang/" + lang + ".yml")));
            var hashes = LanguageUpgrade.previousDefaults(lang);
            assertTrue(LanguageUpgrade.merge(file, defaults, hashes));
            var installed = YamlConfiguration.loadConfiguration(file.toFile());
            assertEquals("custom", installed.getString("command.help_stats"));
            assertTrue(installed.getString("command.help_stats_usage").contains("/fd stats doctor"));
            assertTrue(installed.getString("command.stats_usage_status").contains("doctor"));
            assertEquals(defaults.getString("command.stats_doctor"), installed.getString("command.stats_doctor"));
            assertFalse(LanguageUpgrade.merge(file, defaults, hashes));
        }
    }

    @Test
    void migratesBothPreviousDefaultsButKeepsCustomAddonFormatting() throws Exception {
        var defaults = new YamlConfiguration();
        defaults.loadFromString(Files.readString(Path.of("src/main/resources/lang/zh_cn.yml")));
        var hashes = LanguageUpgrade.previousDefaults("zh_cn");
        for (String prompt : new String[]{"<red>附属统计按玩家生成，请由玩家运行。</red>", "<#A0A0A0>附属详情需要玩家上下文。"}) {
            Path target = Files.createTempFile(folder, "zh_cn", ".yml");
            Files.writeString(target, """
                    command:
                      version_features: '基础 API 满足'
                      version_registered: '{name} / {state}'
                      stats_addon_player_only: '%s'
                    """.formatted(prompt));
            assertTrue(LanguageUpgrade.merge(target, defaults, hashes));
            var installed = YamlConfiguration.loadConfiguration(target.toFile());
            for (String key : new String[]{"command.stats_addon_player_only", "command.version_features", "command.version_compatibility"}) {
                assertEquals(defaults.getString(key), installed.getString(key));
            }
            assertEquals("{name} / {state}", installed.getString("command.version_registered"));
            assertFalse(LanguageUpgrade.merge(target, defaults, hashes));
        }
    }

    @Test
    void doesNotOverwriteParentScalarOrAmbiguousDuplicate() throws Exception {
        Path file = folder.resolve("test.yml");
        var defaults = new YamlConfiguration();
        defaults.set("command.new", "new");
        Files.writeString(file, "command: custom\n");
        assertFalse(LanguageUpgrade.merge(file, defaults, new Properties()));
        assertEquals("command: custom\n", Files.readString(file));
        String ambiguous = "foo: old\nfoo: new\n";
        Files.writeString(file, ambiguous);
        assertThrows(org.yaml.snakeyaml.error.YAMLException.class, () -> LanguageUpgrade.merge(file, defaults, new Properties()));
        assertEquals(ambiguous, Files.readString(file));
    }
}
