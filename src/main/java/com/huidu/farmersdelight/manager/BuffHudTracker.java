package com.huidu.farmersdelight.manager;

import com.huidu.farmersdelight.api.buff.BuffDisplaySettings;
import com.huidu.farmersdelight.api.buff.CustomBuff;
import com.huidu.farmersdelight.api.text.FarmersDelightText;
import com.huidu.farmersdelight.manager.BuffHudSnapshot.Entry;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;

/** Per player. Only the published snapshot crosses the entity-thread boundary. */
final class BuffHudTracker {
    private static final Comparator<Entry> ORDER = Comparator.comparingInt(Entry::priority).reversed()
            .thenComparing(Entry::id);
    private static final Pattern TITLE_ARGUMENT = Pattern.compile("\\s*\\[?%(?:\\d+\\$)?s\\]?");
    private Map<String, Duration> durations = Map.of();
    private final Map<String, Feed> feeds = new HashMap<>();
    private volatile BuffHudSnapshot snapshot = BuffHudSnapshot.EMPTY;
    private BuffHudRenderer lastRenderer;
    private Object lastGlyphGeneration;
    private long lastRefresh;
    private long rotationStart;
    private long nextRotation = Long.MAX_VALUE;

    BuffHudSnapshot snapshot() {
        return snapshot;
    }

    /** Per-tick legacy feeds only trigger a scan on first appearance. The clock samples later updates. */
    boolean feed(String id, float progress, long tick) {
        Feed feed = feeds.get(id);
        if (feed == null) {
            feed = new Feed();
            feeds.put(id, feed);
        }
        feed.percent = Math.round(progress * 100);
        feed.tick = tick;
        return !durations.containsKey(id);
    }

    boolean needsRefresh(long tick, long interval) {
        return tick >= nextRotation || tick - lastRefresh >= interval;
    }

    boolean hide(String id) {
        return feeds.remove(id) != null;
    }

    BuffHudSnapshot refresh(Player player, List<CustomBuff> buffs, Function<CustomBuff, BuffDisplaySettings> settings,
                            BuffHudRenderer renderer, long tick) {
        return refresh(player, buffs, settings, renderer, tick, null);
    }

    BuffHudSnapshot refresh(Player player, List<CustomBuff> buffs, Function<CustomBuff, BuffDisplaySettings> settings,
                            BuffHudRenderer renderer, long tick, String textLocale) {
        List<Entry> entries = new ArrayList<>();
        Map<String, Duration> active = new HashMap<>();
        for (CustomBuff buff : buffs) {
            try {
                if (!buff.isActive(player)) continue;
                BuffDisplaySettings display = settings.apply(buff);
                if (!display.visible()) continue;
                String id = buff.id();
                int seconds = Math.max(0, buff.remainingSeconds(player));
                int level = Math.max(0, buff.level(player));
                String name = textLocale == null ? serverName(buff, id) : BuffBossbarManager.localizedName(buff, textLocale);
                Duration previous = durations.get(id);
                int initial = previous == null || previous.buff != buff || previous.level != level
                        || seconds > previous.seconds ? seconds : previous.initial;
                if (previous != null && previous.buff != buff) feeds.remove(id);
                Feed feed = feeds.get(id);
                int percent = feed != null && tick - feed.tick <= 40 ? feed.percent
                        : initial > 0 ? Math.round(100F * seconds / initial) : 0;
                entries.add(new Entry(id, display.icon(), name, seconds, level, percent, display.showDuration(),
                        display.showAmplifier(), display.priority(), display.category(), effectColor(buff)));
                active.put(id, new Duration(buff, seconds, initial, level));
            } catch (RuntimeException | LinkageError ignored) {
                // One broken reporter must not suppress the rest of the row.
            }
        }
        entries.sort(ORDER);
        durations = active;
        lastRefresh = tick;
        feeds.keySet().retainAll(durations.keySet());
        int pages = renderer.layout().pages(entries.size());
        int page = pages;
        if (pages > 1) {
            // Time changes, feed updates and explicit refreshes must not restart the player's rotation.
            if (lastRenderer != renderer || snapshot.pages() <= 1) rotationStart = tick;
            int interval = renderer.layout().interval();
            long elapsed = tick - rotationStart;
            page = 1 + (int) ((elapsed / interval) % pages);
            nextRotation = tick + interval - elapsed % interval;
        } else {
            nextRotation = Long.MAX_VALUE;
        }
        Object glyphGeneration = renderer.glyphGeneration();
        if (lastRenderer != renderer || lastGlyphGeneration != glyphGeneration
                || page != snapshot.page() || !entries.equals(snapshot.entries())) {
            snapshot = renderer.render(entries, page);
            lastRenderer = renderer;
            lastGlyphGeneration = glyphGeneration;
        }
        return snapshot;
    }

    private static String serverName(CustomBuff buff, String id) {
        String key = buff.nameKey();
        return key == null || key.isBlank() ? id : plainName(FarmersDelightText.serverText(key));
    }

    static String plainName(String translated) {
        // Older addons can supply a title key such as "Tipsy [%s]" in place of a plain name.
        return TITLE_ARGUMENT.matcher(translated).replaceAll("").trim();
    }

    private static int effectColor(CustomBuff buff) {
        try {
            return buff.effectColor();
        } catch (RuntimeException | LinkageError ignored) {
            // A failed color provider still gets a readable meter.
            return -1;
        }
    }

    private record Duration(CustomBuff buff, int seconds, int initial, int level) {}

    private static final class Feed {
        long tick;
        int percent;
    }
}
