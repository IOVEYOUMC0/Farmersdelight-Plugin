package com.huidu.farmersdelight.command;

import com.huidu.farmersdelight.api.statistics.FarmersDelightRuntimeStats.Async;
import com.huidu.farmersdelight.api.statistics.FarmersDelightRuntimeStats.Overview;
import com.huidu.farmersdelight.api.util.DebugToolExtension;
import com.huidu.farmersdelight.api.util.DebugToolRegistry;
import com.huidu.farmersdelight.api.addon.AddonDescription;
import com.huidu.farmersdelight.api.addon.FarmersDelightAddons;
import com.huidu.farmersdelight.command.AddonReport.Compatibility;
import com.huidu.farmersdelight.manager.PerformanceMonitor;
import com.huidu.farmersdelight.manager.TickManager;
import com.huidu.farmersdelight.util.scheduler.AsyncSnapshot;
import io.papermc.paper.plugin.configuration.PluginMeta;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static com.huidu.farmersdelight.command.CommandSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class CommandPanelsTest {
    private final List<Component> output = new ArrayList<>();
    private static final VersionSubCommand.Build BUILD = new VersionSubCommand.Build("1.2.0-beta.3", "142", "abcdef12", "Beta");

    private CommandSender sender(boolean player, String... permissions) {
        var allowed = Set.of(permissions);
        Class<?> type = player ? Player.class : CommandSender.class;
        return (CommandSender) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (self, method, args) -> switch (method.getName()) {
                    case "hasPermission" -> allowed.contains(args[0]);
                    case "locale" -> Locale.forLanguageTag("en-US");
                    case "getWorld" -> null;
                    case "sendMessage" -> {
                        if (!player) assertInstanceOf(String.class, args[0]);
                        output.add(args[0] instanceof Component c ? c : Component.text((String) args[0]));
                        yield null;
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private String text() {
        return output.stream().map(CommandSupport::plain).reduce("", (a, b) -> a + "\n" + b);
    }

    private static Stream<Component> walk(Component component) {
        return Stream.concat(Stream.of(component), component.children().stream().flatMap(CommandPanelsTest::walk));
    }

    private List<ClickEvent> clicks() {
        return output.stream().flatMap(CommandPanelsTest::walk).map(Component::clickEvent)
                .filter(java.util.Objects::nonNull).toList();
    }

    @Test
    void recipeSearchNeedsAQueryAndOnlyEditorsSeeEditStations() throws Exception {
        try (var ignored = CommandTestSupport.locale("en_us")) {
            var recipes = new RecipeSubCommand(null);
            var player = sender(true, BASE_PERMISSION, "farmersdelight.command.recipe");
            assertTrue(recipes.canUse(player));
            assertFalse(recipes.canUse(sender(true, BASE_PERMISSION)));
            recipes.execute(player, "fd", new String[]{"recipe", "search", "pot"});
            assertTrue(text().contains("search"));
            assertEquals(List.of("pot", "board"), recipes.tabComplete(player, new String[]{"recipe", "favorites", ""}));
            assertEquals(List.of("board"), recipes.tabComplete(player, new String[]{"recipe", "recent", "b"}));
            assertTrue(recipes.tabComplete(player, new String[]{"recipe", "edit", ""}).isEmpty());
            assertEquals(List.of("pot", "board"), recipes.tabComplete(sender(true, ADMIN_PERMISSION),
                    new String[]{"recipe", "edit", ""}));
        }
    }

    @Test
    void helpPermissionsAndClickActions() throws Exception {
        try (var ignored = CommandTestSupport.locale("en_us")) {
            var cmd = new FarmersDelightCommand(new VersionSubCommand(null, BUILD), new StatsSubCommand(null),
                    new CleanupSubCommand(null), new ReloadSubCommand(null));
            var player = sender(true, BASE_PERMISSION);
            cmd.onCommand(player, null, "fd", new String[]{});
            assertEquals(List.of(ClickEvent.runCommand("/fd version")), clicks());
            assertFalse(text().contains("cleanup"));
            assertFalse(text().contains("doctor"));
            output.clear();
            cmd.onCommand(player, null, "fd", new String[]{"ver"});
            assertTrue(text().contains("1.2.0-beta.3"));
            assertFalse(text().contains("abcdef12"));
            assertTrue(clicks().isEmpty());
            output.clear();
            cmd.onCommand(player, null, "fd", new String[]{"stats"});
            assertTrue(text().contains("permission"));
            output.clear();
            cmd.onCommand(sender(true), null, "fd", new String[]{"ver"});
            assertFalse(text().contains("1.2.0"));
            output.clear();
            cmd.onCommand(sender(true, BASE_PERMISSION, ADMIN_PERMISSION), null, "fd", new String[]{});
            assertTrue(clicks().contains(ClickEvent.runCommand("/fd stats")));
            assertFalse(clicks().contains(ClickEvent.runCommand("/fd doctor")));
            assertTrue(output.stream().filter(c -> ClickEvent.runCommand("/fd stats").equals(c.clickEvent()))
                    .anyMatch(c -> c.hoverEvent() != null && c.hoverEvent().value() instanceof Component details
                            && plain(details).contains("/fd stats doctor")));
            assertTrue(clicks().contains(ClickEvent.suggestCommand("/fd cleanup ")));
            assertTrue(clicks().contains(ClickEvent.suggestCommand("/fd reload ")));
            assertTrue(output.stream().anyMatch(c -> c.hoverEvent() != null));
        }
    }

    @Test
    void retiredStatsAliasesFollowUnknownCommandHandling() throws Exception {
        try (var ignored = CommandTestSupport.locale("en_us")) {
            var command = new FarmersDelightCommand(new StatsSubCommand(null));
            var admin = sender(false, BASE_PERMISSION, ADMIN_PERMISSION);
            command.onCommand(admin, null, "fd", new String[0]);
            String help = text();
            assertTrue(help.contains("/fd stats doctor"));
            assertFalse(help.contains("perf"));
            for (String input : List.of("perf", "PERF doctor", "perf profile 200 all")) {
                output.clear();
                command.onCommand(admin, null, "fd", input.split(" "));
                assertEquals(help, text(), input);
            }
            String usage = plain(message(admin, "command.stats_usage_status"));
            for (String input : List.of("stats status", "stats sample 200 all", "stats detail", "stats addons")) {
                output.clear();
                command.onCommand(admin, null, "fd", input.split(" "));
                assertEquals(1, output.size(), input);
                assertEquals(usage, plain(output.getFirst()), input);
            }
        }
    }

    @Test
    void doctorIsAnAdminOnlyStatsActionWithNoExtraArguments() throws Exception {
        try (var ignored = CommandTestSupport.locale("en_us")) {
            var command = new FarmersDelightCommand(new StatsSubCommand(null));
            var console = sender(false, BASE_PERMISSION, ADMIN_PERMISSION);
            assertEquals(List.of("stats"), command.onTabComplete(console, null, "fd", new String[]{""}));
            for (String name : List.of("stats", "STATS")) {
                assertEquals(List.of("doctor"), command.onTabComplete(console, null, "fd", new String[]{name, "DO"}));
                assertTrue(command.onTabComplete(console, null, "fd", new String[]{name, "doctor", ""}).isEmpty());
                output.clear();
                command.onCommand(console, null, "fd", new String[]{name, "Doctor", "extra"});
                assertEquals(1, output.size());
                assertTrue(text().contains("/fd stats doctor"));
                assertTrue(text().contains("No arguments"));
                for (var denied : List.of(sender(true, BASE_PERMISSION), sender(false, ADMIN_PERMISSION))) {
                    output.clear();
                    assertTrue(command.onTabComplete(denied, null, "fd", new String[]{name, "do"}).isEmpty());
                    command.onCommand(denied, null, "fd", new String[]{name, "doctor"});
                    assertTrue(text().contains("permission"));
                }
            }
            output.clear();
            command.onCommand(console, null, "fd", new String[]{"doctor"});
            assertTrue(text().contains("/fd stats doctor"));
            assertFalse(text().contains("/fd doctor"));
        }
    }

    @Test
    void doctorCanOpenDuringSamplingAndReturnToOverview() throws Exception {
        try (var ignored = CommandTestSupport.locale("zh_cn")) {
            var admin = sender(true, BASE_PERMISSION, ADMIN_PERMISSION);
            var pool = new AsyncSnapshot(12, 3, 1, 2);
            for (boolean recording : List.of(false, true)) {
                output.clear();
                StatsSubCommand.overview(admin, overview(sample(recording, false), pool));
                assertTrue(text().contains("诊断"));
                assertTrue(clicks().contains(ClickEvent.runCommand("/fd stats doctor")));
                assertEquals(!recording, clicks().contains(ClickEvent.suggestCommand("/fd stats profile")));
            }
            output.clear();
            StatsDiagnostics.finish(admin, "2");
            assertEquals(List.of(ClickEvent.runCommand("/fd stats"), ClickEvent.runCommand("/fd stats doctor")), clicks());
        }
    }

    @Test
    void doctorShowsStorageFailureAndCountsOnlyCompletedArchives(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        try (var ignored = CommandTestSupport.locale("en_us")) {
            var admin = sender(false, ADMIN_PERMISSION);
            var status = new com.huidu.farmersdelight.recipe.RecipeDiscoveryManager.StorageStatus(true, true, true, 2, 3);
            StatsDiagnostics.show(admin, 10, 20, status, new AsyncSnapshot(100, 90, 5, 2), true, List.of());
            assertTrue(text().contains("failed"));
            assertTrue(text().contains("restart"));
            assertFalse(text().contains("{"));
            java.nio.file.Files.createFile(dir.resolve("one.pot.nbt"));
            java.nio.file.Files.createFile(dir.resolve("two.items"));
            java.nio.file.Files.createFile(dir.resolve("three.tmp"));
            assertEquals("2", StatsDiagnostics.recoveryCount(dir));
        }
    }

    @Test
    void clipboardIsAnAllowlistedSummaryAndParametersAreLiteral() throws Exception {
        try (var ignored = CommandTestSupport.locale("en_us")) {
            var player = sender(true, BASE_PERMISSION, ADMIN_PERMISSION);
            var items = new ArrayList<AddonReport>();
            for (String bad : List.of("<click:run_command:'/op bad'>x</click>", "127.0.0.1", "C:/keys",
                    "jdbc:mysql://host", "00112233-4455-6677-8899-aabbccddeeff", "password=secret", "{state}")) {
                items.add(new AddonReport(bad, "1.1", AddonReport.State.DEPENDENCY, Compatibility.UNKNOWN));
            }
            var env = new VersionSubCommand.Environment("1.21.5", "Paper", "1.21.5-20", "21", "26.9.1", 4, items);
            VersionSubCommand.show(player, BUILD, env, 1);
            String clip = VersionSubCommand.diagnostic(BUILD, env);
            assertTrue(clicks().contains(ClickEvent.copyToClipboard(clip)));
            assertTrue(clip.contains("abcdef12"));
            assertTrue(clip.contains("26.8.2"));
            assertTrue(items.stream().noneMatch(a -> clip.contains(a.name())));
            assertTrue(text().contains("{state}"));
            assertTrue(text().contains("<click:"));
            assertFalse(clicks().contains(ClickEvent.runCommand("/op bad")));
            var pathEnv = new VersionSubCommand.Environment("/srv/private/plugins", "Paper", "1.21.5-20",
                    "21", "26.9.1", 4, items);
            String pathReport = VersionSubCommand.diagnostic(BUILD, pathEnv);
            assertFalse(pathReport.contains("/srv/private/plugins"));
            assertTrue(pathReport.contains("Minecraft unknown"));
            output.clear();
            VersionSubCommand.show(sender(false), BUILD, env, 0);
            assertTrue(text().contains("Java 21"));
            assertTrue(clicks().isEmpty());
        }
    }

    @Test
    void compatibilityIsOnHoverExceptForWarningsAndPlainTextConsole() throws Exception {
        var env = new VersionSubCommand.Environment("1.21.5", "Paper", "20", "21", "26.9.1", 4, List.of(
                new AddonReport("Bridge", "1", AddonReport.State.DEPENDENCY, Compatibility.UNKNOWN),
                new AddonReport("Inactive", "2", AddonReport.State.DISABLED, Compatibility.UNKNOWN),
                new AddonReport("Working", "3", AddonReport.State.REGISTERED, Compatibility.COMPATIBLE),
                new AddonReport("Unsupported", "4", AddonReport.State.REGISTERED, Compatibility.MISSING_API),
                new AddonReport("Custom", "5", AddonReport.State.REGISTERED, Compatibility.UNKNOWN)));
        for (String locale : List.of("zh_cn", "en_us")) {
            boolean zh = locale.equals("zh_cn");
            String ok = zh ? "兼容性  正常" : "Compatibility  OK";
            String unknown = zh ? "兼容性  未知" : "Compatibility  Unknown";
            String missing = zh ? "兼容性  缺少接口" : "Compatibility  Missing API";
            try (var ignored = CommandTestSupport.locale(locale)) {
                output.clear();
                VersionSubCommand.show(sender(true), BUILD, env, 1);
                assertTrue(text().contains(zh ? "已启用附属（3）" : "Enabled addons (3)"));
                assertTrue(text().contains(zh ? "关联插件  Bridge" : "Related plugin  Bridge"));
                assertTrue(text().contains(zh ? "未启用  Inactive" : "Disabled  Inactive"));
                assertTrue(text().indexOf("Working") < text().indexOf("Bridge"));
                assertTrue(text().contains("Unsupported 4 " + missing));
                assertFalse(text().contains(ok));
                assertFalse(text().contains(unknown));
                for (String label : List.of("- Working 3", "- Custom 5")) {
                    Component row = output.stream().filter(c -> plain(c).equals(label)).findFirst().orElseThrow();
                    assertEquals(label.contains("Working") ? ok : unknown,
                            plain(assertInstanceOf(Component.class, row.hoverEvent().value())));
                }
                output.clear();
                VersionSubCommand.show(sender(false), BUILD, env, 0);
                assertTrue(text().contains("Working 3 " + ok));
                assertTrue(text().contains("Bridge 1 " + unknown));
                assertTrue(text().contains("Unsupported 4 " + missing));
                assertTrue(VersionSubCommand.diagnostic(BUILD, env).contains("state=registered compatibility=missing_api"));
            }
        }
    }

    @Test
    void metadataDoesNotBorrowAnotherBuildsCommit() {
        var data = "version=1.2.0-beta.3\nbuild=142\ncommit=abcdef12\nchannel=Beta\n".getBytes(StandardCharsets.UTF_8);
        assertEquals(BUILD, VersionSubCommand.Build.load(BUILD.version(), new ByteArrayInputStream(data)));
        assertEquals("unknown", VersionSubCommand.Build.load("1.2.0", new ByteArrayInputStream(data)).commit());
        assertEquals("local", VersionSubCommand.Build.load("1.2.0", null).number());
    }

    @Test
    void addonListDeduplicatesAndSeparatesRegistrationDependencyAndDisabled() {
        Plugin fd = dependency("FarmersDelight", true, false);
        Plugin owner = dependency("Owner", true, false);
        Plugin inactive = dependency("Other", false, true);
        Plugin soft = dependency("Soft", true, true);
        Plugin unrelated = dependency("NotAddon", true, false);
        var plugins = new Plugin[]{fd, inactive, soft, owner, unrelated, dependency("SOFT", false, true)};
        var reports = AddonReport.collect(fd, plugins, Set.of(), Set.of(owner), plugin -> null, 4, feature -> true);
        assertEquals(3, reports.size());
        assertEquals(List.of(AddonReport.State.DISABLED, AddonReport.State.REGISTERED, AddonReport.State.DEPENDENCY),
                reports.stream().map(AddonReport::state).toList());
        assertTrue(reports.stream().allMatch(a -> a.compatibility() == Compatibility.UNKNOWN));
        assertTrue(AddonReport.collect(fd, new Plugin[]{fd, unrelated}, Set.of(), Set.of(), plugin -> null, 4, f -> true).isEmpty());
    }

    @Test
    void descriptionsAreOwnedByPluginInstanceAndDoNotRequireAStaticDependency() {
        Plugin fd = dependency("FarmersDelight", true, false);
        Plugin addon = dependency("ThirdParty", true, false);
        Plugin[] plugins = {fd, addon};
        try {
            FarmersDelightAddons.register(addon, 4, Set.of(" Custom "));
            assertNull(FarmersDelightAddons.description(dependency("ThirdParty", true, false)));
            var missing = AddonReport.collect(fd, plugins, Set.of(), Set.of(), FarmersDelightAddons::description,
                    4, feature -> !feature.equals("custom")).getFirst();
            assertEquals(Compatibility.MISSING_API, missing.compatibility());
            assertEquals(AddonReport.State.REGISTERED, missing.state());
            assertEquals(Compatibility.MISSING_API, AddonReport.collect(fd, plugins, Set.of(), Set.of(),
                    FarmersDelightAddons::description, 3, feature -> true).getFirst().compatibility());
            FarmersDelightAddons.register(addon, new AddonDescription(0, Set.of()));
            assertEquals(Compatibility.COMPATIBLE, AddonReport.collect(fd, plugins, Set.of(), Set.of(),
                    FarmersDelightAddons::description, 4, feature -> false).getFirst().compatibility());
        } finally {
            FarmersDelightAddons.unregister(addon);
        }
        assertNull(FarmersDelightAddons.description(addon));
        Plugin disabled = dependency("Disabled", false, true);
        FarmersDelightAddons.register(disabled, 0, Set.of());
        assertNull(FarmersDelightAddons.description(disabled));
    }

    @Test
    void addonRequirementsAreValidatedAndSnapshotted() {
        var features = new java.util.HashSet<>(Set.of(" Example "));
        var description = new AddonDescription(4, features);
        features.clear();
        assertEquals(Set.of("example"), description.requiredFeatures());
        assertThrows(UnsupportedOperationException.class, () -> description.requiredFeatures().clear());
        assertThrows(IllegalArgumentException.class, () -> new AddonDescription(-1, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new AddonDescription(4, Set.of(" ")));
    }

    private static Plugin dependency(String name, boolean enabled, boolean soft) {
        var meta = Proxy.newProxyInstance(PluginMeta.class.getClassLoader(), new Class<?>[]{PluginMeta.class},
                (self, method, args) -> switch (method.getName()) {
                    case "getVersion" -> "1.0";
                    case "getPluginSoftDependencies" -> soft ? List.of("farmersdelight") : List.of();
                    case "getPluginDependencies" -> List.of();
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (self, method, args) -> switch (method.getName()) {
                    case "getPluginMeta" -> meta;
                    case "getName" -> name;
                    case "isEnabled" -> enabled;
                    case "equals" -> args[0] == self;
                    case "hashCode" -> System.identityHashCode(self);
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    @Test
    void profileStatesAndConsoleWorldDoNotFabricateMeasurements() throws Exception {
        var pool = new AsyncSnapshot(12, 3, 1, 2);
        var sender = sender(false);
        try (var ignored = CommandTestSupport.locale("zh_cn")) {
            StatsSubCommand.overview(sender, overview(sample(false, false), pool));
            assertTrue(text().contains("不适用"));
            assertTrue(text().contains("尚未开始"));
            assertTrue(text().contains("运行 6"));
            assertFalse(text().contains("P95"));
            output.clear();
            StatsSubCommand.overview(sender, overview(sample(true, false), pool));
            assertTrue(text().contains("采样中"));
            assertTrue(text().contains("/fd stats doctor"));
            assertTrue(clicks().isEmpty());
            assertFalse(text().contains("/fd stats profile"));
            output.clear();
            StatsSubCommand.overview(sender, overview(sample(false, true), pool));
            assertTrue(text().contains("已完成"));
            output.addAll(StatsSubCommand.detailRows(sender, sample(false, true), pool));
            assertTrue(text().contains("P50 1.000"));
            assertTrue(text().contains("P99 3.000"));
            assertTrue(text().contains("MSPT"));
            output.clear();
            output.addAll(StatsSubCommand.detailRows(sender, sample(false, false), pool));
            assertFalse(text().contains("平均"));
            assertFalse(text().contains("P50"));
        }
    }

    @Test
    void featureProfileShowsAllThreePercentiles() throws Exception {
        var sender = sender(false);
        var timing = new PerformanceMonitor.TimingSnapshot(3, 6_000_000, 3_000_000, 3_000_000,
                new long[]{1_000_000, 2_000_000, 3_000_000});
        var snapshot = new TickManager.PerformanceSnapshot(0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                0, 1, false, new long[0], Map.of(), Map.of(PerformanceMonitor.Feature.COOKING_POT, timing),
                100, 0);
        try (var ignored = CommandTestSupport.locale("zh_cn")) {
            output.addAll(StatsSubCommand.detailRows(sender, snapshot, new AsyncSnapshot(0, 0, 0, 0)));
            assertTrue(text().contains("P50 2.000"));
            assertTrue(text().contains("P95 3.000"));
            assertTrue(text().contains("P99 3.000"));
            assertFalse(text().contains("{p50}"));
            assertFalse(text().contains("{p99}"));
        }
    }

    private static Overview overview(TickManager.PerformanceSnapshot sample, AsyncSnapshot pool) {
        return new Overview(sample.currentActiveBlocks(), sample.snapshotActiveBlocks(), sample.pendingAdditions(),
                sample.pendingRemovals(), sample.tickBudget(), sample.tickInterval(), sample.state(),
                new Async(pool.submitted(), pool.completed(), pool.rejected(), pool.queueDepth()), sample.lastActiveBlocks());
    }

    private static TickManager.PerformanceSnapshot sample(boolean active, boolean hasData) {
        long[] times = hasData ? new long[]{3000000, 1000000} : new long[0];
        return new TickManager.PerformanceSnapshot(times.length, 4000000, 1000000, 3000000, 1, 1, 32, 30, 1,
                2, 100, 4, active, times, Map.of(), Map.of(), hasData ? 12000000 : 0, 0);
    }

    @Test
    void addonStatusOnlyOnDemandAndPagedWithNoMiniMessageInjection() throws Exception {
        var sender = sender(true, BASE_PERMISSION, ADMIN_PERMISSION);
        var cmd = new FarmersDelightCommand(new StatsSubCommand(null));
        var ext = new DebugToolExtension() {
            public String name() { return "tester"; }
            public List<String> status(Player player) {
                return List.of("<click:run_command:'/op bad'>x</click>", "2", "3", "4", "5", "6", "7", "last");
            }
            public Map<String, Long> metrics() { return Map.of("tester.count", 9L); }
        };
        try (var ignored = CommandTestSupport.locale("en_us")) {
            DebugToolRegistry.register(ext);
            assertEquals(List.of("tester"), cmd.onTabComplete(sender, null, "fd", new String[]{"stats", "addon", "test"}));
            assertTrue(cmd.onTabComplete(sender, null, "fd", new String[]{"stats", "addons", "test"}).isEmpty());
            cmd.onCommand(sender, null, "fd", new String[]{"stats", "addon", "tester"});
            assertTrue(text().contains("<click:"));
            assertFalse(text().contains("last"));
            assertEquals(List.of(ClickEvent.runCommand("/fd stats addon tester 2")), clicks());
            output.clear();
            cmd.onCommand(sender, null, "fd", new String[]{"stats", "addon", "tester", "2"});
            assertTrue(text().contains("last"));
            assertTrue(text().contains("tester.count = 9"));
        } finally {
            DebugToolRegistry.unregister(ext.name(), ext);
        }
    }

    @Test
    void addonMetricsAreAvailableToConsoleWithoutPlayerContext() throws Exception {
        var sender = sender(false, BASE_PERMISSION, ADMIN_PERMISSION);
        var cmd = new FarmersDelightCommand(new StatsSubCommand(null));
        var ext = new DebugToolExtension() {
            public String name() { return "metrics-test"; }
            public Map<String, Long> metrics() { return Map.of("tracked", 4L); }
            public List<String> status(Player player) {
                if (player == null) throw new IllegalArgumentException("player context is required");
                return List.of("player report");
            }
        };
        try (var ignored = CommandTestSupport.locale("en_us")) {
            DebugToolRegistry.register(ext);
            cmd.onCommand(sender, null, "fd", new String[]{"stats", "addon", "metrics-test"});
            assertTrue(text().contains("tracked = 4"));
            assertFalse(text().contains("Could not load addon stats"));
            assertFalse(text().contains("player report"));
        } finally {
            DebugToolRegistry.unregister(ext.name(), ext);
        }
    }
}
