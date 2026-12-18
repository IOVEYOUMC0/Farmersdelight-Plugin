package com.huidu.farmersdelight.command;

import com.huidu.farmersdelight.api.statistics.FarmersDelightRuntimeStats.Async;
import com.huidu.farmersdelight.api.statistics.FarmersDelightRuntimeStats.Overview;
import com.huidu.farmersdelight.api.util.DebugToolExtension;
import com.huidu.farmersdelight.api.util.DebugToolRegistry;
import com.huidu.farmersdelight.command.AddonReport.Compatibility;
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
    void helpPermissionsAndClickActions() throws Exception {
        try (var ignored = CommandTestSupport.locale("en_us")) {
            var cmd = new FarmersDelightCommand(new VersionSubCommand(null, BUILD), new StatsSubCommand(null),
                    new CleanupSubCommand(null), new ReloadSubCommand(null));
            var player = sender(true, BASE_PERMISSION);
            cmd.onCommand(player, null, "fd", new String[]{});
            assertEquals(List.of(ClickEvent.runCommand("/fd version")), clicks());
            assertFalse(text().contains("cleanup"));
            output.clear();
            cmd.onCommand(player, null, "fd", new String[]{"ver"});
            assertTrue(text().contains("1.2.0-beta.3"));
            assertFalse(text().contains("abcdef12"));
            assertTrue(clicks().isEmpty());
            output.clear();
            cmd.onCommand(player, null, "fd", new String[]{"perf"});
            assertTrue(text().contains("permission"));
            output.clear();
            cmd.onCommand(sender(true), null, "fd", new String[]{"ver"});
            assertFalse(text().contains("1.2.0"));
            output.clear();
            cmd.onCommand(sender(true, BASE_PERMISSION, ADMIN_PERMISSION), null, "fd", new String[]{});
            assertTrue(clicks().contains(ClickEvent.runCommand("/fd stats")));
            assertTrue(clicks().contains(ClickEvent.suggestCommand("/fd cleanup ")));
            assertTrue(clicks().contains(ClickEvent.suggestCommand("/fd reload ")));
            assertTrue(output.stream().anyMatch(c -> c.hoverEvent() != null));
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
        var reports = AddonReport.collect(fd, plugins, Set.of(), Set.of(owner), Set.of(), 4, feature -> true);
        assertEquals(3, reports.size());
        assertEquals(List.of(AddonReport.State.DISABLED, AddonReport.State.REGISTERED, AddonReport.State.DEPENDENCY),
                reports.stream().map(AddonReport::state).toList());
        assertTrue(reports.stream().allMatch(a -> a.compatibility() == Compatibility.UNKNOWN));
        assertTrue(AddonReport.collect(fd, new Plugin[]{fd, unrelated}, Set.of(), Set.of(), Set.of(), 4, f -> true).isEmpty());
    }

    @Test
    void knownEntrypointsUseFeatureChecksAndRecognizeNonJoiningVillagerIntegration() {
        Plugin fd = dependency("FarmersDelight", true, false);
        Plugin vd = dependency("VillagersDelight", true, false, "com.huidu.villagersdelight.core.VillagersDelightPlugin");
        Plugin bbq = dependency("BarbequesDelight", true, true, "com.huidu.barbequesdelight.BarbequesDelight");
        Plugin[] plugins = {fd, vd, bbq};
        var namespaces = Set.of("barbequesdelight");
        var missing = AddonReport.collect(fd, plugins, Set.of(), Set.of(), namespaces, 4,
                feature -> !feature.equals("region-task-settlement"));
        assertEquals(2, missing.size());
        assertEquals(Compatibility.MISSING_API, missing.getFirst().compatibility());
        assertEquals(AddonReport.State.DEPENDENCY, missing.getLast().state());
        assertEquals(Compatibility.UNKNOWN, missing.getLast().compatibility());
        var supported = AddonReport.collect(fd, plugins, Set.of(), Set.of(), namespaces, 4, feature -> true);
        assertEquals(Compatibility.COMPATIBLE, supported.getFirst().compatibility());
    }

    private static Plugin dependency(String name, boolean enabled, boolean soft) {
        return dependency(name, enabled, soft, "example." + name);
    }

    private static Plugin dependency(String name, boolean enabled, boolean soft, String main) {
        var meta = Proxy.newProxyInstance(PluginMeta.class.getClassLoader(), new Class<?>[]{PluginMeta.class},
                (self, method, args) -> switch (method.getName()) {
                    case "getMainClass" -> main;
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
        };
        try (var ignored = CommandTestSupport.locale("en_us")) {
            DebugToolRegistry.register(ext);
            cmd.onCommand(sender, null, "fd", new String[]{"perf", "addons", "tester"});
            assertTrue(text().contains("<click:"));
            assertFalse(text().contains("last"));
            assertEquals(List.of(ClickEvent.runCommand("/fd stats addon tester 2")), clicks());
            output.clear();
            cmd.onCommand(sender, null, "fd", new String[]{"stats", "addon", "tester", "2"});
            assertTrue(text().contains("last"));
        } finally {
            DebugToolRegistry.unregister(ext.name(), ext);
        }
    }
}
