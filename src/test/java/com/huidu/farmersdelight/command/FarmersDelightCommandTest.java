package com.huidu.farmersdelight.command;

import com.huidu.farmersdelight.manager.PerformanceMonitor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FarmersDelightCommandTest {

    @Test
    void statisticsMessagesHaveMatchingBundledTranslationsAndPlaceholders() throws Exception {
        var english = new YamlConfiguration();
        var chinese = new YamlConfiguration();
        english.loadFromString(Files.readString(Path.of("src/main/resources/lang/en_us.yml")));
        chinese.loadFromString(Files.readString(Path.of("src/main/resources/lang/zh_cn.yml")));
        var source = Files.readString(Path.of(
                "src/main/java/com/huidu/farmersdelight/command/StatsSubCommand.java"));
        var keys = new HashSet<>(Pattern.compile("command\\.stats_[a-z_]+(?=\")").matcher(source).results()
                .map(match -> match.group()).toList());
        keys.remove("command.stats_feature_");
        for (var feature : PerformanceMonitor.Feature.values()) {
            keys.add("command.stats_feature_" + feature.id());
        }
        var placeholder = Pattern.compile("\\{[a-z_]+}");
        for (String key : keys) {
            assertNotNull(english.getString(key), key);
            assertNotNull(chinese.getString(key), key);
            assertEquals(placeholder.matcher(english.getString(key)).results().map(match -> match.group()).sorted().toList(),
                    placeholder.matcher(chinese.getString(key)).results().map(match -> match.group()).sorted().toList(), key);
        }
    }

    @Test
    void statsCompletesOnlyCanonicalActionsWithoutDebugTools() {
        FarmersDelightCommand command = new FarmersDelightCommand(new StatsSubCommand(null));
        CommandSender admin = sender("farmersdelight.command", "farmersdelight.admin");
        for (String root : List.of("fd", "farmersdelight")) {
            assertEquals(List.of("profile", "details", "addon", "doctor"), command.onTabComplete(
                    admin, null, root, new String[]{"stats", ""}));
            assertEquals(List.of("profile"), command.onTabComplete(admin, null, root, new String[]{"STATS", "pro"}));
            assertEquals(List.of("handheld", "handheld_display"), command.onTabComplete(admin, null, root,
                    new String[]{"stats", "profile", "200", "HAND"}));
            assertEquals(List.of("cooking_pot"), command.onTabComplete(admin, null, root,
                    new String[]{"stats", "profile", "200", "cooking"}));
            assertEquals(List.of(), command.onTabComplete(admin, null, root, new String[]{"perf", ""}));
            assertEquals(List.of(), command.onTabComplete(admin, null, root, new String[]{"perf", "profile", ""}));
            assertEquals(List.of(), command.onTabComplete(admin, null, root, new String[]{"stats", "sample", ""}));
        }
    }

    @Test
    void completesEmptyPaperArgumentsAndPreservesFilteringAndPermissions() {
        FarmersDelightCommand command = new FarmersDelightCommand(
                new RecipeSubCommand(null), new ReloadSubCommand(null));
        CommandSender admin = sender("farmersdelight.command", "farmersdelight.command.recipe", "farmersdelight.admin");

        for (String alias : List.of("fd", "farmersdelight")) {
            assertEquals(List.of("recipe", "reload"), command.onTabComplete(admin, null, alias, new String[0]));
            assertEquals(List.of("recipe", "reload"), command.onTabComplete(admin, null, alias, new String[]{""}));
            assertEquals(List.of("reload"), command.onTabComplete(admin, null, alias, new String[]{"REL"}));
            assertEquals(List.of("config"), command.onTabComplete(admin, null, alias, new String[]{"reload", "con"}));
            assertEquals(List.of(), command.onTabComplete(admin, null, alias, new String[]{"unknown", ""}));
        }

        CommandSender player = sender("farmersdelight.command", "farmersdelight.command.recipe");
        assertEquals(List.of("recipe"), command.onTabComplete(player, null, "fd", new String[0]));
        assertEquals(List.of(), command.onTabComplete(player, null, "fd", new String[]{"reload", ""}));
        assertEquals(List.of(), command.onTabComplete(sender(), null, "fd", new String[0]));
    }

    @Test
    void buffCompletionOffersCanonicalIdsWhileAcceptingUniqueShortIds() throws Exception {
        var sharedOne = new BuffCommandBatchTest.TestBuff("shared");
        var sharedTwo = new com.huidu.farmersdelight.api.buff.CustomBuff() {
            @Override public String id() { return "other:shared"; }
            @Override public boolean isActive(org.bukkit.entity.Player player) { return false; }
            @Override public void remove(org.bukkit.entity.Player player) { }
        };
        var unique = new com.huidu.farmersdelight.api.buff.CustomBuff() {
            @Override public String id() { return "test_command:unique"; }
            @Override public boolean isActive(org.bukkit.entity.Player player) { return false; }
            @Override public void remove(org.bukkit.entity.Player player) { }
        };
        com.huidu.farmersdelight.api.buff.CustomBuffRegistry.register(sharedOne);
        com.huidu.farmersdelight.api.buff.CustomBuffRegistry.register(sharedTwo);
        com.huidu.farmersdelight.api.buff.CustomBuffRegistry.register(unique);
        try {
            var command = new BuffSubCommand(null);
            var all = command.tabComplete(sender(), new String[]{"buff", "give", "Steve", ""});
            assertTrue(all.containsAll(List.of("other:shared", "test_command:shared", "test_command:unique")));
            assertTrue(!all.contains("unique"));
            assertTrue(!all.contains("shared"));
            assertEquals(List.of("test_command:shared", "test_command:unique"),
                    command.tabComplete(sender(), new String[]{"buff", "give", "Steve", "test_command:"}));
            assertEquals(List.of(), command.tabComplete(sender(), new String[]{"buff", "give", "Steve", "uni"}));
            assertEquals(List.of(),
                    command.tabComplete(sender(), new String[]{"buff", "give", "Steve", "sha"}));
            var resolve = BuffSubCommand.class.getDeclaredMethod("resolveBuff", String.class);
            resolve.setAccessible(true);
            assertSame(sharedOne, resolve.invoke(command, "test_command:shared"));
            assertSame(unique, resolve.invoke(command, "unique"));
            assertNull(resolve.invoke(command, "shared"));
        } finally {
            com.huidu.farmersdelight.api.buff.CustomBuffRegistry.unregister(sharedOne);
            com.huidu.farmersdelight.api.buff.CustomBuffRegistry.unregister(sharedTwo);
            com.huidu.farmersdelight.api.buff.CustomBuffRegistry.unregister(unique);
        }
    }

    private static CommandSender sender(String... permissions) {
        Set<String> allowed = Set.of(permissions);
        return (CommandSender) Proxy.newProxyInstance(CommandSender.class.getClassLoader(),
                new Class<?>[]{CommandSender.class}, (proxy, method, args) -> {
                    if (method.getName().equals("hasPermission")) {
                        return allowed.contains(args[0]);
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }
}
