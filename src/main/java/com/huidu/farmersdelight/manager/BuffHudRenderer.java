package com.huidu.farmersdelight.manager;

import com.huidu.farmersdelight.api.config.ConfigSectionReader;
import com.huidu.farmersdelight.api.text.FarmersDelightText;
import com.huidu.farmersdelight.manager.BuffHudSnapshot.Entry;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.ShadowColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.function.Function;

/** Each row is one vanilla boss event. All offsets are relative to its own centered 182px title. */
final class BuffHudRenderer {
    static final Key FONT = Key.key("farmersdelight:buff_hud");
    private static final int WIDTH = 182;
    private static final int PITCH = 20;
    private static final int[] COLORS = {0xecb83c, 0xdc5261, 0x66c687, 0xad8bec, 0xfc9a45, 0x65bde1};
    private final BuffHudLayout layout;
    private final BuffHudBackground background;
    private final Map<String, String> icons;
    private final Function<String, Component> glyph;
    private volatile Object glyphGeneration = new Object();

    BuffHudRenderer(ConfigurationSection display) {
        this(display, FarmersDelightText::glyph);
    }

    BuffHudRenderer(ConfigurationSection display, Function<String, Component> glyph) {
        this.glyph = glyph;
        this.layout = BuffHudLayout.read(display);
        this.background = BuffHudBackground.read(display);
        this.icons = new HashMap<>();
        ConfigurationSection buffs = display == null ? null : display.getConfigurationSection("buffs");
        if (buffs != null) {
            for (String id : buffs.getKeys(false)) {
                ConfigurationSection entry = buffs.getConfigurationSection(id);
                if (entry == null) continue;
                String icon = ConfigSectionReader.optionalString(entry, "hud-icon");
                if (icon != null) icons.put(id, icon);
            }
        }
    }

    BuffHudLayout layout() {
        return layout;
    }

    BuffHudBackground background() {
        return background;
    }

    void invalidateGlyphs() {
        glyphGeneration = new Object();
    }

    Object glyphGeneration() {
        return glyphGeneration;
    }

    BuffHudSnapshot render(List<Entry> entries) {
        return render(entries, 1);
    }

    BuffHudSnapshot render(List<Entry> entries, int page) {
        if (entries.isEmpty()) return BuffHudSnapshot.EMPTY;
        List<List<Entry>> rows = layout.rows(entries, page);
        List<BuffHudSnapshot.Row> lines = new ArrayList<>(rows.size());
        for (List<Entry> row : rows) {
            int extra = layout.showCount() && rows.size() == 1 ? entries.size() - row.size() : 0;
            lines.add(renderRow(row, extra));
        }
        return new BuffHudSnapshot(entries, lines, page, layout.pages(entries.size()));
    }

    private BuffHudSnapshot.Row renderRow(List<Entry> entries, int extra) {
        int count = entries.size();
        // Reserve only the count's actual width plus a gap. A five-character clock needs the full pitch.
        String more = extra > 99 ? "99+" : "+" + extra;
        int badgeWidth = extra > 0 ? more.length() * 4 + 2 : 0;
        int left = (WIDTH - count * PITCH - badgeWidth) / 2;
        Line line = new Line(background.rail());
        StringJoiner text = new StringJoiner("   ");
        int minPercent = 100;
        for (int i = 0; i < count; i++) {
            Entry entry = entries.get(i);
            int center = left + PITCH * i + PITCH / 2;
            int symbol = Math.floorMod(entry.id().hashCode(), COLORS.length);
            drawIcon(line, center, entry, symbol);
            int pixels = Math.round(14 * entry.percent() / 100F);
            if (pixels > 0 && entry.showDuration() && entry.seconds() > 0) {
                int rgb = entry.effectColor();
                if (rgb < 0 || rgb > 0xffffff) rgb = COLORS[symbol];
                line.draw(center - 7, Component.text((char) (0xe00f + pixels), TextColor.color(rgb)),
                        pixels + 1);
            }
            String label = entry.name();
            if (entry.showAmplifier() && entry.level() > 1) {
                line.draw(center + 3, Component.text((char) (0xe030 + Math.min(10, entry.level()))), 6);
                label += " ×" + entry.level();
            }
            if (entry.showDuration() && entry.seconds() > 0) {
                minPercent = Math.min(minPercent, entry.percent());
                String time = clock(entry.seconds());
                int width = time.length() * 4 - (time.contains(":") ? 1 : 0);
                line.draw(center - width / 2, Component.text(time), width);
                label += " " + FarmersDelightText.formatDuration(entry.seconds());
            }
            text.add(label);
        }
        if (extra > 0) {
            line.draw(left + PITCH * count + 2, Component.text(more), more.length() * 4);
            text.add("+" + extra);
        }
        return new BuffHudSnapshot.Row(text.toString(), line.finish(), Math.max(0, minPercent) / 100F);
    }

    private void drawIcon(Line line, int center, Entry entry, int symbol) {
        Component image = icon(entry.id(), symbol);
        Key font = image.font();
        // The client measures the rightmost ink, including any left padding. CE exposes no advance.
        // Transparent 18px originals declare their measured advance in their font. Older packs
        // supply a complete 16px frame and must not receive a second one.
        int advance = font == null ? 17 : switch (font.value()) {
            case "buff_icons_9" -> 9;
            case "buff_icons_10" -> 10;
            default -> BuffHudBackground.FONT.equals(font) ? (symbol == 0 ? 8 : 10) : 17;
        };
        if (advance == 17) {
            line.draw(center - 8, image, advance);
            return;
        }
        if (!Component.empty().equals(background.fill())) {
            line.draw(center - 7, background.fill(), 15);
            line.draw(center - 8, background.border(entry.category()), 17);
        }
        line.draw(center - 4, image, advance);
    }

    private Component icon(String id, int symbol) {
        String image = icons.getOrDefault(id, id.replace(":", ":buff_hud_"));
        try {
            if (!image.isBlank()) {
                Component icon = glyph.apply(image);
                if (icon != null && !Component.empty().equals(icon)) return icon;
            }
        } catch (RuntimeException | LinkageError ignored) {
            // A missing addon pack cannot change the width of the following slots.
        }
        return Component.text((char) (0xe070 + symbol)).font(BuffHudBackground.FONT);
    }

    static String clock(int seconds) {
        if (seconds < 3600) return FarmersDelightText.formatDuration(seconds);
        int hours = seconds / 3600;
        int minutes = seconds / 60 % 60;
        if (hours < 100) return hours + "h" + (minutes < 10 ? "0" : "") + minutes;
        return hours > 999 ? "999h+" : hours + "h";
    }

    /** A bitmap advances by its rightmost opaque column plus one. Space glyphs move without drawing. */
    private static final class Line {
        private final TextComponent.Builder title = Component.text()
                .font(FONT).color(NamedTextColor.WHITE).shadowColor(ShadowColor.none())
                .decoration(TextDecoration.BOLD, false).decoration(TextDecoration.ITALIC, false);
        private int cursor;

        Line(boolean rail) {
            if (rail) {
                title.content("\ue000");
                cursor = WIDTH + 1;
            }
        }

        void draw(int left, Component part, int advance) {
            move(left - cursor);
            title.append(part);
            cursor = left + advance;
        }

        private void move(int delta) {
            if (delta == 0) return;
            StringBuilder spaces = new StringBuilder();
            int sign = Integer.signum(delta);
            for (int distance = Math.abs(delta); distance != 0; distance &= distance - 1) {
                spaces.append((char) (0xe200 + sign * Integer.lowestOneBit(distance)));
            }
            title.append(Component.text(spaces.toString()));
        }

        Component finish() {
            move(WIDTH - cursor);
            return title.build();
        }
    }
}
