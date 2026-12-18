package com.huidu.farmersdelight.command;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import static com.huidu.farmersdelight.command.CommandSupport.plain;
import static org.junit.jupiter.api.Assertions.*;

class ActionFeedbackTest {
    private final List<Component> chat = new ArrayList<>();
    private final List<String> log = new ArrayList<>();

    @Test
    void aSingleReceiptHasLocalizedHoverDetailsOrReadableConsoleText() throws Exception {
        for (var locale : List.of(Locale.SIMPLIFIED_CHINESE, Locale.US)) {
            try (var ignored = CommandTestSupport.locale(locale.toString().toLowerCase(Locale.ROOT))) {
                String phase = locale.equals(Locale.US) ? "Config" : "配置";
                long[] times = {12_000_000L, 0, 0, 0, 0};
                var player = player(locale, true);
                var success = ReloadCommandReporter.receipt(player, 128, 0, times, "3/8");
                assertTrue(plain(success).contains("128 ms"));
                assertFalse(plain(success).contains("12ms"));
                assertFalse(plain(success).contains("\n"));
                assertTrue(tree(success).anyMatch(node -> node.hoverEvent() != null
                        && node.hoverEvent().value() instanceof Component detail
                        && plain(detail).contains(phase + " 12ms") && plain(detail).contains("3/8")));
                var issues = ReloadCommandReporter.receipt(console(), 128, 7, times, "3/8");
                assertTrue(plain(issues).contains("7"));
                assertTrue(plain(issues).contains(phase + " 12ms"));
                assertTrue(plain(issues).contains("3/8"));
                assertFalse(plain(issues).contains("{"));
                var noPhases = ReloadCommandReporter.receipt(player, 5, 0, new long[5], "");
                assertTrue(plain(noPhases).endsWith("5 ms"));
            }
        }
    }

    @Test
    void localizesBuffsAndUsesTheActualCountsWithoutParsingThePlayerName() throws Exception {
        try (var ignored = CommandTestSupport.locale("zh_cn")) {
            Player sender = player(Locale.SIMPLIFIED_CHINESE, true);
            var buff = new BuffCommandBatchTest.TestBuff("demo");
            String name = "<red>{level}";
            Component single = BuffSubCommand.given(sender, name, buff, 1, 100, new BuffCommandBatch(1, 0, 0, 1));
            assertTrue(plain(single).contains(name));
            assertTrue(plain(single).contains("厨锅 I · 1:40"));
            assertFalse(plain(single).contains(buff.id()));
            assertTrue(tree(single).anyMatch(node -> node.hoverEvent() != null
                    && node.hoverEvent().value() instanceof Component detail && plain(detail).equals(buff.id())));
            Component batch = BuffSubCommand.given(sender, name, buff, 2, 3661, new BuffCommandBatch(3, 4, 5, 3));
            assertTrue(plain(batch).contains("II · 1:01:01"));
            assertTrue(plain(batch).contains("成功 3 失败 4 跳过 5"));
            assertFalse(plain(batch).contains(name));
            assertEquals("厨锅 (test_command:demo)", plain(BuffSubCommand.display(console(), buff)));
            var unknown = new BuffCommandBatchTest.TestBuff("missing") {
                @Override public String nameKey() { return ""; }
            };
            assertEquals(unknown.id(), plain(BuffSubCommand.display(sender, unknown)));
        }
    }

    @Test
    void bundledAddonKeysWorkWithoutAClientResourcePackAndKeepServerOverrides() throws Exception {
        var buff = new BuffCommandBatchTest.TestBuff("brew") {
            @Override public String nameKey() { return "buff.test_command.brew"; }
        };
        try (var ignored = CommandTestSupport.locale("zh_cn")) {
            assertEquals("微醺 (test_command:brew)", plain(BuffSubCommand.display(console(), buff)));
            assertEquals("微醺", plain(BuffSubCommand.display(player(Locale.SIMPLIFIED_CHINESE, true), buff)));
            assertEquals("Tipsy", plain(BuffSubCommand.display(player(Locale.US, true), buff)));
            assertEquals("厨锅 (test_command:demo)", plain(BuffSubCommand.display(console(), new BuffCommandBatchTest.TestBuff("demo"))));
        }
    }

    @Test
    void discoveryButtonsRequirePermissionAndOnlyQueriesCanRunDirectly() throws Exception {
        try (var ignored = CommandTestSupport.locale("en_us")) {
            assertEquals("Grilling (barbequesdelight:grilling)", plain(RecipeSubCommand.typeName(console(), "barbequesdelight:grilling")));
            assertEquals("third:unknown", plain(RecipeSubCommand.typeName(console(), "third:unknown")));
            var command = new RecipeSubCommand(null);
            String[] args = {"recipes", "discovery"};
            command.execute(player(Locale.US, false), "fd", args);
            assertEquals(1, chat.size());
            assertFalse(plain(chat.getFirst()).contains("discovery"));
            assertTrue(tree(chat.getFirst()).noneMatch(node -> node.clickEvent() != null));
            chat.clear();
            command.execute(player(Locale.US, true), "fd", args);
            assertEquals(2, chat.size());
            assertTrue(plain(chat.getFirst()).contains("unlock|lock"));
            var buttons = tree(chat.getLast()).map(Component::clickEvent).filter(java.util.Objects::nonNull).toList();
            assertEquals(List.of(ClickEvent.runCommand("/fd recipe discovery status"),
                    ClickEvent.suggestCommand("/fd recipe discovery unlock "),
                    ClickEvent.suggestCommand("/fd recipe discovery lock ")), buttons);
            command.execute(console(), "fd", args);
            assertEquals(1, log.size());
            assertTrue(log.getFirst().contains("/fd recipe discovery"));
            assertTrue(log.getFirst().contains("--page=2"));
        }
    }

    @Test
    void invalidNumbersAndExtraCleanupArgumentsAreRejectedBeforeAnyMutation() throws Exception {
        try (var ignored = CommandTestSupport.locale("en_us")) {
            var buff = new BuffSubCommand(null);
            for (String duration : List.of("0", "-3", "1.5", "2147483647", "9999999999999")) {
                buff.execute(console(), "fd", new String[]{"effect", "add", "@a", "comfort", duration});
            }
            assertEquals(5, log.size());
            assertTrue(log.stream().allMatch(line -> line.contains("positive")));
            new CleanupSubCommand(null).execute(console(), "fd", new String[]{"cleanup", "typo"});
            assertTrue(log.getLast().contains("/fd cleanup"));
        }
    }

    private static Stream<Component> tree(Component component) {
        return Stream.concat(Stream.of(component), component.children().stream().flatMap(ActionFeedbackTest::tree));
    }

    private Player player(Locale locale, boolean allowed) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "locale" -> locale;
                    case "hasResourcePack" -> false;
                    case "hasPermission" -> allowed;
                    case "sendMessage" -> { chat.add((Component) args[0]); yield null; }
                    default -> throw new AssertionError(method);
                });
    }

    private CommandSender console() {
        return (CommandSender) Proxy.newProxyInstance(CommandSender.class.getClassLoader(), new Class<?>[]{CommandSender.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "hasPermission" -> true;
                    case "sendMessage" -> { log.add((String) args[0]); yield null; }
                    default -> throw new AssertionError(method);
                });
    }
}
