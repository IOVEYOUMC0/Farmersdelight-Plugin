package com.huidu.farmersdelight.manager;

import com.huidu.farmersdelight.api.config.ConfigSectionReader;
import com.huidu.farmersdelight.api.config.InvalidConfigKeyException;
import com.huidu.farmersdelight.manager.BuffHudSnapshot.Entry;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Pagination affects the displayed rows only. Slot placeholders keep the full registry order. */
record BuffHudLayout(int limit, Mode mode, int fixed, int interval, boolean showCount) {
    enum Mode { ROTATING, COMPACT, MULTIPLE_ROWS }

    private static final Comparator<Entry> OVERFLOW_ORDER = Comparator.comparingInt(Entry::priority).reversed()
            .thenComparing(entry -> !"harmful".equals(entry.category()))
            .thenComparing(entry -> !(entry.showDuration() && entry.seconds() > 0 && entry.seconds() <= 10))
            .thenComparing(Entry::id);

    static BuffHudLayout read(ConfigurationSection display) {
        int limit = Math.clamp(ConfigSectionReader.optionalInt(display, "hud-max-icons", 8), 1, 8);
        if (display != null && display.isSet("overflow") && !display.isConfigurationSection("overflow")) {
            throw new InvalidConfigKeyException(display, "overflow", display.get("overflow"), "a section", null);
        }
        ConfigurationSection overflow = display == null ? null : display.getConfigurationSection("overflow");
        String value = ConfigSectionReader.optionalString(overflow, "mode", "rotating");
        Mode mode;
        try {
            mode = Mode.valueOf(value.trim().replace('-', '_').toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            throw new InvalidConfigKeyException(overflow, "mode", value, "rotating, compact or multiple_rows", invalid);
        }
        int fixed = Math.clamp(ConfigSectionReader.optionalInt(overflow, "fixed-icons", 4), 0, limit - 1);
        int interval = Math.max(20, ConfigSectionReader.optionalInt(overflow, "rotation-interval-ticks", 80));
        return new BuffHudLayout(limit, mode, fixed, interval,
                ConfigSectionReader.optionalBoolean(overflow, "show-count", true));
    }

    int pages(int size) {
        if (size == 0) return 0;
        return mode == Mode.ROTATING && size > limit ? Math.ceilDiv(size - fixed, limit - fixed) : 1;
    }

    List<List<Entry>> rows(List<Entry> entries, int page) {
        if (entries.isEmpty()) return List.of();
        if (entries.size() <= limit) return List.of(entries);
        List<Entry> ordered = new ArrayList<>(entries);
        ordered.sort(OVERFLOW_ORDER);
        if (mode == Mode.MULTIPLE_ROWS) {
            List<List<Entry>> rows = new ArrayList<>();
            for (int i = 0; i < ordered.size(); i += limit) {
                rows.add(ordered.subList(i, Math.min(i + limit, ordered.size())));
            }
            return rows;
        }
        if (page == 1 || mode == Mode.COMPACT) return List.of(ordered.subList(0, limit));
        // Fill the short last page from the start of the rotating segment. Fixed icons never shift.
        List<Entry> row = new ArrayList<>(ordered.subList(0, fixed));
        int offset = (page - 1) * (limit - fixed);
        for (int i = 0; i < limit - fixed; i++) {
            row.add(ordered.get(fixed + (offset + i) % (ordered.size() - fixed)));
        }
        return List.of(row);
    }
}
