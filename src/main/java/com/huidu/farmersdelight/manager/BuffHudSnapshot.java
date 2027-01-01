package com.huidu.farmersdelight.manager;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;

import java.util.List;

/** Published on the player's owning thread. Readers never hold players, live buffs or CE handles. */
public final class BuffHudSnapshot {
    static final BuffHudSnapshot EMPTY = new BuffHudSnapshot(List.of(), "", Component.empty());

    private final List<Entry> entries;
    private final List<Row> rows;
    private final int page;
    private final int pages;

    public BuffHudSnapshot(List<Entry> entries, String text, Component title) {
        this(entries, entries.isEmpty() ? List.of() : List.of(new Row(text, title)), 1, 1);
    }

    BuffHudSnapshot(List<Entry> entries, List<Row> rows, int page, int pages) {
        this.entries = List.copyOf(entries);
        this.rows = List.copyOf(rows);
        this.page = rows.isEmpty() ? 0 : page;
        this.pages = rows.isEmpty() ? 0 : pages;
    }

    public List<Entry> entries() {
        return entries;
    }

    public int page() {
        return page;
    }

    public int pages() {
        return pages;
    }

    public List<Row> rows() {
        return rows;
    }

    public String text() {
        return rows.isEmpty() ? "" : rows.getFirst().text();
    }

    public Component title() {
        return rows.isEmpty() ? Component.empty() : rows.getFirst().title();
    }

    public String miniMessage() {
        return rows.isEmpty() ? "" : rows.getFirst().miniMessage();
    }

    public static final class Row {
        private final String text;
        private final Component title;
        private final float progress;
        private volatile String serialized;

        Row(String text, Component title) {
            this(text, title, 1F);
        }

        Row(String text, Component title, float progress) {
            this.text = text;
            this.title = title;
            this.progress = progress;
        }

        public String text() {
            return text;
        }

        public Component title() {
            return title;
        }

        /** The lowest visible timed percentage in this row, or a full bar without timers. */
        float progress() {
            return progress;
        }

        public String miniMessage() {
            String cached = serialized;
            if (cached == null) serialized = cached = MiniMessage.miniMessage().serialize(title);
            return cached;
        }
    }

    public record Entry(String id, String icon, String name, int seconds, int level, int percent,
                        boolean showDuration, boolean showAmplifier, int priority, String category, int effectColor) {
        public Entry(String id, String icon, String name, int seconds, int level, int percent,
                     boolean showDuration, boolean showAmplifier, int priority, String category) {
            this(id, icon, name, seconds, level, percent, showDuration, showAmplifier, priority, category, -1);
        }
    }
}
