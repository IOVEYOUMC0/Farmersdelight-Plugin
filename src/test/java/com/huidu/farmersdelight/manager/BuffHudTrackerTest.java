package com.huidu.farmersdelight.manager;

import com.huidu.farmersdelight.api.buff.BuffDisplaySettings;
import com.huidu.farmersdelight.api.buff.CustomBuff;
import net.kyori.adventure.text.Component;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class BuffHudTrackerTest {
    private final BuffHudTracker tracker = new BuffHudTracker();
    private final BuffHudRenderer renderer = new BuffHudRenderer(null, image -> Component.empty());
    private final Buff a = new Buff("demo:a", 60, 3);
    private final Buff b = new Buff("demo:b", 120, 5);

    @Test
    void independentlyTracksRenewalLevelAndRegrantWithoutAssumingFiveMinutes() {
        assertEquals(100, frame(a, b).entries().getFirst().percent());
        a.seconds = 15;
        b.seconds = 60;
        var next = frame(a, b);
        assertEquals(50, next.entries().getFirst().percent());
        assertEquals(25, next.entries().getLast().percent());
        a.seconds = 30;
        assertEquals(100, frame(a).entries().getFirst().percent());
        a.level = 2;
        a.seconds = 20;
        assertEquals(100, frame(a).entries().getFirst().percent());
        a.seconds = 0;
        assertSame(BuffHudSnapshot.EMPTY, frame(a));
        a.seconds = 5;
        assertEquals(100, frame(a).entries().getFirst().percent());
        assertEquals(100, frame(new Buff("demo:a", 1, 3)).entries().getFirst().percent());
    }

    @Test
    void feedsAvoidPerTickRescansAndExpireWithoutAProducer() {
        assertTrue(tracker.feed(a.id, 0.4F, 0));
        assertEquals(40, frame(a).entries().getFirst().percent());
        assertFalse(tracker.needsRefresh(21, 2));
        assertTrue(tracker.needsRefresh(22, 2));
        for (int tick = 1; tick <= 20; tick++) assertFalse(tracker.feed(a.id, 0.25F, tick));
        a.seconds = 30;
        assertEquals(25, frame(a).entries().getFirst().percent());
        assertEquals(50, tracker.refresh(null, List.of(a), CustomBuff::display, renderer, 61)
                .entries().getFirst().percent());
        assertTrue(tracker.hide(a.id));
        assertFalse(tracker.hide(a.id));
    }

    @Test
    void aLateHighPriorityEntryMovesToTheFrontAndBrokenOrHiddenEntriesDisappear() {
        var first = frame(a);
        assertSame(first, frame(a));
        Buff broken = new Buff("demo:broken", 42, 99) {
            @Override public boolean isActive(Player player) { throw new NoClassDefFoundError(); }
        };
        Buff hidden = new Buff("demo:hidden", 50, 99);
        hidden.visible = false;
        var result = frame(a, b, hidden, broken);
        assertEquals(List.of("demo:b", "demo:a"), result.entries().stream().map(BuffHudSnapshot.Entry::id).toList());
        assertThrows(UnsupportedOperationException.class, () -> result.entries().clear());
        assertEquals(1, first.entries().size());
        b.priority = 3;
        assertEquals("demo:a", frame(b, a).entries().getFirst().id());
        assertEquals("Tipsy", BuffHudTracker.plainName("Tipsy [%s]"));
        assertEquals("Comfort", BuffHudTracker.plainName("Comfort %1$s"));
    }

    @Test
    void bedrockTextFollowsPlayerLocaleWithoutReplacingTheGraphicalPlaceholder() {
        Buff comfort = new Buff("farmersdelight:comfort", 84, 1) {
            @Override public String nameKey() { return "buff.farmersdelight.comfort.title"; }
        };
        comfort.level = 2;
        var chinese = tracker.refresh(null, List.of(comfort), CustomBuff::display, renderer, 20, "zh_cn");
        assertEquals("舒适 ×2 1:24", chinese.text());
        var english = tracker.refresh(null, List.of(comfort), CustomBuff::display, renderer, 40, "en_us");
        assertEquals("Comfort ×2 1:24", english.text());
        assertEquals(BuffHudRenderer.FONT, english.title().font());
        assertEquals(chinese.miniMessage(), english.miniMessage());
    }

    @Test
    void meterUsesRegisteredRgbAndBrokenColorDoesNotHideTheSlot() {
        Buff tint = new Buff("demo:tint", 90, 1) {
            @Override public int effectColor() { return 0x5a32bf; }
            @Override public int particleColor(int level) { return 0xabcdef; }
        };
        var first = frame(tint);
        assertEquals(0x5a32bf, first.entries().getFirst().effectColor());
        assertTrue(first.miniMessage().toLowerCase(java.util.Locale.ROOT).contains("#5a32bf"));
        Buff broken = new Buff("demo:tint", 90, 1) {
            @Override public int effectColor() { throw new NoSuchMethodError(); }
        };
        var second = frame(broken);
        assertNotSame(first, second);
        assertEquals(-1, second.entries().getFirst().effectColor());
        assertFalse(second.miniMessage().toLowerCase(java.util.Locale.ROOT).contains("#5a32bf"));
    }

    @Test
    void staticBuffsRotateEvenOneTickAfterAnExplicitRefreshAndKeepSlotOrder() {
        var config = new YamlConfiguration();
        config.set("hud-max-icons", 1);
        var small = new BuffHudRenderer(config, key -> Component.empty());
        List<CustomBuff> buffs = List.of(a, b);
        var first = tracker.refresh(null, buffs, CustomBuff::display, small, 7);
        assertEquals(1, first.page());
        assertEquals(2, first.pages());
        assertSame(first, tracker.refresh(null, buffs, CustomBuff::display, small, 86));
        assertTrue(tracker.needsRefresh(87, 2));
        var second = tracker.refresh(null, buffs, CustomBuff::display, small, 87);
        assertEquals(2, second.page());
        assertNotEquals(first.text(), second.text());
        assertEquals(first.entries(), second.entries());
        assertEquals(1, tracker.refresh(null, buffs, CustomBuff::display, small, 167).page());
    }

    @Test
    void fontReloadRefreshesStaticEntriesWithoutRestartingRotation() {
        var config = new YamlConfiguration();
        config.set("hud-max-icons", 1);
        var glyph = new AtomicReference<Component>(Component.text("old"));
        var small = new BuffHudRenderer(config, key -> glyph.get());
        List<CustomBuff> buffs = List.of(a, b);
        tracker.refresh(null, buffs, CustomBuff::display, small, 10);
        var old = tracker.refresh(null, buffs, CustomBuff::display, small, 95);
        assertEquals(2, old.page());
        assertTrue(old.title().children().contains(Component.text("old")));
        glyph.set(Component.text("new"));
        small.invalidateGlyphs();
        var refreshed = tracker.refresh(null, buffs, CustomBuff::display, small, 96);
        assertEquals(2, refreshed.page());
        assertEquals(old.entries(), refreshed.entries());
        assertTrue(refreshed.title().children().contains(Component.text("new")));
        assertFalse(refreshed.title().children().contains(Component.text("old")));
        assertSame(refreshed, tracker.refresh(null, buffs, CustomBuff::display, small, 97));
    }

    @Test
    void clocksDoNotResetPagesButReloadOrEndingOverflowRestartsRotation() {
        var config = new YamlConfiguration();
        config.set("hud-max-icons", 1);
        config.set("overflow.rotation-interval-ticks", 40);
        var small = new BuffHudRenderer(config, key -> Component.empty());
        List<CustomBuff> buffs = List.of(a, b);
        tracker.refresh(null, buffs, CustomBuff::display, small, 20);
        a.seconds--;
        tracker.refresh(null, buffs, CustomBuff::display, small, 40);
        a.seconds--;
        assertEquals(2, tracker.refresh(null, buffs, CustomBuff::display, small, 60).page());
        var reloaded = new BuffHudRenderer(config, key -> Component.empty());
        assertEquals(1, tracker.refresh(null, buffs, CustomBuff::display, reloaded, 61).page());
        assertEquals(2, tracker.refresh(null, buffs, CustomBuff::display, reloaded, 101).page());
        assertEquals(1, tracker.refresh(null, List.of(a), CustomBuff::display, reloaded, 102).pages());
        assertEquals(1, tracker.refresh(null, buffs, CustomBuff::display, reloaded, 103).page());
        var empty = tracker.refresh(null, List.of(), CustomBuff::display, reloaded, 104);
        assertEquals(0, empty.pages());
        assertEquals(0, empty.page());
        assertTrue(empty.rows().isEmpty());
    }

    private BuffHudSnapshot frame(CustomBuff... buffs) {
        return tracker.refresh(null, List.of(buffs), CustomBuff::display, renderer, 20);
    }

    private static class Buff implements CustomBuff {
        final String id;
        int seconds;
        int level = 1;
        int priority;
        boolean visible = true;

        Buff(String id, int seconds, int priority) {
            this.id = id;
            this.seconds = seconds;
            this.priority = priority;
        }

        @Override public String id() { return id; }
        @Override public boolean isActive(Player player) { return seconds > 0; }
        @Override public int level(Player player) { return level; }
        @Override public int remainingSeconds(Player player) { return seconds; }
        @Override public void remove(Player player) { seconds = 0; }
        @Override public BuffDisplaySettings display() {
            return new BuffDisplaySettings("", priority, true, true, "beneficial", visible);
        }
    }
}
