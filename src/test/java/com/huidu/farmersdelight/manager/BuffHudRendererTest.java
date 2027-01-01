package com.huidu.farmersdelight.manager;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huidu.farmersdelight.api.config.InvalidConfigKeyException;
import com.huidu.farmersdelight.manager.BuffHudSnapshot.Entry;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

class BuffHudRendererTest {
    private static final String PACK = "/craftengine/farmersdelight/";
    private static final String ASSETS = PACK + "resourcepack/assets/farmersdelight/";
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    @Test
    void measuresThePackagedBitmapAlphaAndSpaceAdvancesForEveryRowSize() throws Exception {
        Map<Character, Integer> advances = readAdvances();
        int[] times = {1, 90, 605, 3599, 3600, 5999, 6000, 36000, Integer.MAX_VALUE};
        for (int limit : List.of(-1, 1, 6, 8, 99)) {
            YamlConfiguration config = new YamlConfiguration();
            config.set("hud-max-icons", limit);
            BuffHudRenderer renderer = new BuffHudRenderer(config, key -> Component.empty());
            List<Entry> entries = new ArrayList<>();
            for (int n = 1; n <= 25; n++) {
                entries.add(new Entry("demo:b" + n, "", "B" + n, times[(n - 1) % times.length], n, n * 4,
                        true, true, n, "beneficial"));
                BuffHudSnapshot result = renderer.render(entries);
                assertEquals(BuffHudRenderer.FONT, result.title().font());
                String raw = PLAIN.serialize(result.title());
                assertEquals(182, raw.chars().map(c -> advances.get((char) c)).sum(), result.text());
                assertEquals(1, raw.chars().filter(c -> c == 0xe000).count());
                assertEquals(Math.min(n, Math.clamp(limit, 1, 8)),
                        raw.chars().filter(c -> c >= 0xe070 && c <= 0xe075).count());
                assertEquals(n, result.entries().size());
            }
        }
    }

    @Test
    void roundTripsFontAndTimeAsACompleteMiniMessageTitle() {
        BuffHudRenderer renderer = new BuffHudRenderer(null, key -> Component.empty());
        var frame = renderer.render(List.of(new Entry("demo:x", "", "X", 84, 2, 50, true, true, 0, "beneficial")));
        assertEquals("X ×2 1:24", frame.text());
        assertTrue(PLAIN.serialize(frame.title()).contains("\ue016"), "half of a 14-pixel meter");
        Component decoded = MiniMessage.miniMessage().deserialize(frame.miniMessage());
        assertEquals(PLAIN.serialize(frame.title()), PLAIN.serialize(decoded));
        assertTrue(frame.miniMessage().contains("farmersdelight:buff_hud"));
        assertSame(frame.miniMessage(), frame.miniMessage());
        assertTrue(PLAIN.serialize(decoded).contains("1:24"));
        assertEquals("", renderer.render(List.of()).miniMessage());
    }

    @Test
    void nativeProgressUsesOnlyVisibleTimersOnTheDisplayedPage() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("hud-max-icons", 2);
        config.set("overflow.fixed-icons", 0);
        var renderer = new BuffHudRenderer(config, key -> Component.empty());
        var timed = new Entry("demo:a", "", "Comfort", 84, 2, 70, true, true, 4, "beneficial");
        var shorter = new Entry("demo:b", "", "Nourishment", 48, 3, 40, true, false, 3, "beneficial");
        var hidden = new Entry("demo:c", "", "Hidden", 1, 4, 1, false, false, 2, "neutral");
        var permanent = new Entry("demo:d", "", "Permanent", 0, 1, 0, true, true, 1, "neutral");
        var entries = List.of(timed, shorter, hidden, permanent);
        var first = renderer.render(entries, 1).rows().getFirst();
        assertEquals("Comfort ×2 1:24   Nourishment 0:48   +2", first.text());
        assertEquals(0.4F, first.progress());
        var next = renderer.render(entries, 2).rows().getFirst();
        assertEquals("Hidden   Permanent   +2", next.text());
        assertEquals(1F, next.progress());
        assertEquals(0.7F, renderer.render(List.of(timed, hidden)).rows().getFirst().progress());
    }

    @Test
    void clocksStayWithinFiveCharactersWithoutWrappingAtOneHour() {
        assertEquals("59:59", BuffHudRenderer.clock(3599));
        assertEquals("1h00", BuffHudRenderer.clock(3600));
        assertEquals("11h10", BuffHudRenderer.clock(40200));
        assertEquals("100h", BuffHudRenderer.clock(360000));
        assertEquals("999h+", BuffHudRenderer.clock(Integer.MAX_VALUE));
    }

    @Test
    void limitsAffectOnlyTheRowAndFlagsDoNotLeakTimeOrLevel() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("hud-max-icons", 1);
        config.set("buffs.demo:a.hud-icon", "demo:custom");
        var requested = new ArrayList<String>();
        BuffHudRenderer renderer = new BuffHudRenderer(config, id -> {
            requested.add(id);
            throw new NoClassDefFoundError();
        });
        Entry one = new Entry("demo:a", "legacy", "First", 90, 3, 50, false, false, 4, "neutral");
        Entry two = new Entry("demo:b", "", "Second", 120, 2, 100, true, true, 1, "harmful");
        var frame = renderer.render(List.of(one, two));
        assertEquals(List.of("demo:custom"), requested);
        assertEquals("First   +1", frame.text());
        assertEquals("legacy", frame.entries().getFirst().icon());
        assertFalse(PLAIN.serialize(frame.title()).contains("1:30"));
        assertFalse(PLAIN.serialize(frame.title()).contains("\ue016"));
        assertEquals(2, frame.entries().size());
        renderer.render(List.of(two));
        assertEquals("demo:buff_hud_b", requested.getLast());
    }

    @Test
    void theBundledDefaultUsesOriginalCeImagesWithTheMeasuredAdvance() throws Exception {
        var config = YamlConfiguration.loadConfiguration(reader("/buff-config.yml"));
        assertEquals("icon_hud", config.getString("display.backend"));
        assertEquals(8, config.getInt("display.hud-max-icons"));
        assertEquals(BuffHudLayout.read(null), BuffHudLayout.read(config.getConfigurationSection("display")));
        assertEquals(BuffHudBackground.read(null), BuffHudBackground.read(config.getConfigurationSection("display")));
        var images = YamlConfiguration.loadConfiguration(reader(PACK + "configuration/buff_hud.yml"));
        for (String id : List.of("comfort", "nourishment")) {
            var section = Objects.requireNonNull(images.getConfigurationSection("images.farmersdelight:buff_hud_" + id));
            assertEquals(9, section.getInt("ascent"));
            assertEquals(9, section.getInt("height"));
            String path = ASSETS + "textures/" + section.getString("file").split(":")[1];
            try (var input = getClass().getResourceAsStream(path)) {
                var image = ImageIO.read(input);
                assertEquals(18, image.getWidth());
                assertEquals(18, image.getHeight());
                assertEquals(0, image.getRGB(0, 0) >>> 24);
                int last = 0;
                for (int x = 0; x < image.getWidth(); x++) {
                    for (int y = 0; y < image.getHeight(); y++) {
                        if ((image.getRGB(x, y) >>> 24) > 0) last = x + 1;
                    }
                }
                assertEquals("farmersdelight:buff_icons_" + (Math.round(last / 2F) + 1), section.getString("font"));
            }
        }
    }

    @Test
    void mixedArtworkAndLegacyFramesUseTheSamePitchWithOrWithoutTheRail() throws Exception {
        var widths = readAdvances();
        widths.put('a', 9);
        widths.put('b', 10);
        widths.put('c', 17);
        for (int opacity : List.of(0, 25, 50, 75, 100)) {
            for (boolean rail : List.of(true, false)) {
                var config = new YamlConfiguration();
                config.set("background.icon-opacity", opacity);
                config.set("background.rail", rail);
                var renderer = new BuffHudRenderer(config, key -> switch (key) {
                    case "demo:buff_hud_1" -> Component.text('a').font(Key.key("demo:buff_icons_9"));
                    case "demo:buff_hud_2" -> Component.text('b').font(Key.key("demo:buff_icons_10"));
                    case "demo:buff_hud_3" -> Component.text('c').font(Key.key("legacy:buff_icons"));
                    default -> Component.empty();
                });
                var frame = renderer.render(entries(4));
                String text = PLAIN.serialize(frame.title());
                assertEquals(rail ? 1 : 0, text.chars().filter(c -> c == 0xe000).count());
                assertEquals(opacity == 0 ? 0 : 3, text.chars().filter(c -> c == 0xe050 + opacity / 25).count());
                assertEquals(opacity == 0 ? 0 : 3, text.chars().filter(c -> c == 0xe060 + opacity / 25).count());
                int cursor = 0;
                for (char c : text.toCharArray()) {
                    if (c == 'a') assertEquals(57, cursor);
                    if (c == 'b') assertEquals(77, cursor);
                    if (c == 'c') assertEquals(93, cursor);
                    if (c >= 0xe070 && c <= 0xe075) assertEquals(117, cursor);
                    cursor += widths.get(c);
                }
                assertEquals(182, cursor);
                assertEquals(text, PLAIN.serialize(MiniMessage.miniMessage().deserialize(frame.miniMessage())));
                assertTrue(frame.miniMessage().contains("demo:buff_icons_9"));
                assertTrue(frame.miniMessage().contains("demo:buff_icons_10"));
                assertTrue(frame.miniMessage().contains("legacy:buff_icons"));
                assertEquals(4, text.chars().filter(c -> c == 0xe01d).count(), "progress stays visible");
            }
        }
    }

    @Test
    void backgroundsSupportCategoryBordersAndDoNotTintTheArtwork() {
        var config = new YamlConfiguration();
        config.set("background.color", "#143244");
        config.set("background.border-color", "#222222");
        config.set("background.harmful-border-color", "#ba3210");
        config.set("background.neutral-border-color", "#567abc");
        var renderer = new BuffHudRenderer(config, key -> Component.text("x").font(Key.key("demo:buff_icons_9")));
        for (String category : List.of("beneficial", "harmful", "neutral")) {
            var frame = renderer.render(List.of(new Entry("demo:abc", "", "Y", 90, 2, 50, true, true, 0, category)));
            var layers = frame.title().children().stream()
                    .filter(c -> BuffHudBackground.FONT.equals(c.font())).toList();
            assertEquals(2, layers.size());
            assertEquals(0x143244, layers.getFirst().color().value());
            int expected = switch (category) {
                case "neutral" -> 0x567abc;
                case "harmful" -> 0xba3210;
                default -> 0x222222;
            };
            assertEquals(expected, layers.getLast().color().value());
            var icon = frame.title().children().stream()
                    .filter(c -> Key.key("demo:buff_icons_9").equals(c.font())).findFirst().orElseThrow();
            assertNull(icon.color());
            assertEquals(0xffffff, frame.title().color().value());
            assertEquals("Y ×2 1:30", frame.text());
        }
    }

    @Test
    void alphaVariantsHaveDisjointFillAndBorderAndPreserveTheAdvance() throws Exception {
        String path = ASSETS + "textures/font/buff_background/";
        try (var fills = getClass().getResourceAsStream(path + "fill.png");
             var borders = getClass().getResourceAsStream(path + "border.png")) {
            var fill = ImageIO.read(fills);
            var border = ImageIO.read(borders);
            var advances = readAdvances();
            int[] alphas = {64, 128, 191, 255};
            for (int i = 0; i < 4; i++) {
                assertEquals(15, advances.get((char) (0xe051 + i)));
                assertEquals(17, advances.get((char) (0xe061 + i)));
                for (int y = 0; y < 26; y++) {
                    for (int x = 0; x < 32; x++) {
                        boolean inner = x >= 2 && x < 30 && y >= 2 && y < 24;
                        assertEquals(inner ? 0 : alphas[i], border.getRGB(32 * i + x, y) >>> 24);
                        if (inner) assertEquals(alphas[i], fill.getRGB(28 * i + x - 2, y - 2) >>> 24);
                    }
                }
            }
        }
    }

    @Test
    void rotatingPagesKeepFixedSlotsAndCoverAllBuffsWithNoDuplicateInAnyRow() {
        var config = new YamlConfiguration();
        for (int limit = 1; limit <= 8; limit++) {
            config.set("hud-max-icons", limit);
            for (int fixed : List.of(-1, 0, 4, 7, 10)) {
                config.set("overflow.fixed-icons", fixed);
                BuffHudLayout layout = BuffHudLayout.read(config);
                assertEquals(Math.clamp(fixed, 0, limit - 1), layout.fixed());
                for (int count = 1; count <= 25; count++) {
                    List<Entry> entries = entries(count);
                    var seen = new HashSet<Entry>();
                    for (int page = 1; page <= layout.pages(count); page++) {
                        var rows = layout.rows(entries, page);
                        assertEquals(1, rows.size());
                        var row = rows.getFirst();
                        assertEquals(Math.min(count, limit), row.size());
                        assertEquals(row.size(), new HashSet<>(row).size());
                        int pinned = Math.min(count, layout.fixed());
                        assertEquals(entries.subList(0, pinned), row.subList(0, pinned));
                        seen.addAll(row);
                    }
                    assertEquals(new HashSet<>(entries), seen);
                }
            }
        }
    }

    @Test
    void shortLastPageWrapsAndUsesTheSameIconPositionsAndRealFontAdvances() throws Exception {
        var renderer = new BuffHudRenderer(null, image -> Component.empty());
        var advances = readAdvances();
        for (int size : List.of(9, 10, 12, 13, 18, 108)) {
            var entries = entries(size);
            var first = renderer.render(entries);
            assertEquals(Math.ceilDiv(size - 4, 4), first.pages());
            for (int page = 1; page <= first.pages(); page++) {
                var row = renderer.render(entries, page);
                assertTrue(row.text().endsWith("+" + (size - 8)));
                assertEquals(entries, row.entries());
                assertEquals(page, row.page());
                assertEquals(1, row.rows().size());
                int cursor = 0;
                List<Integer> icons = new ArrayList<>();
                for (char c : PLAIN.serialize(row.title()).toCharArray()) {
                    if (c >= 0xe070 && c <= 0xe075) icons.add(cursor);
                    cursor += advances.get(c);
                }
                assertEquals(182, cursor);
                assertEquals(8, icons.size());
                int firstX = size < 18 ? 12 : 10;
                for (int i = 0; i < 8; i++) assertEquals(firstX + i * 20, icons.get(i));
            }
        }
        var ten = entries(10);
        assertEquals(List.of(0, 1, 2, 3, 8, 9, 4, 5),
                renderer.layout().rows(ten, 2).getFirst().stream().map(ten::indexOf).toList());
    }

    @Test
    void multipleRowsKeepAllEffectsAndCompactCanSuppressTheCount() throws Exception {
        var config = new YamlConfiguration();
        config.set("overflow.mode", "multiple_rows");
        var entries = entries(18);
        var frame = new BuffHudRenderer(config, key -> Component.empty()).render(entries);
        assertEquals(1, frame.pages());
        assertEquals(3, frame.rows().size());
        assertEquals(frame.text(), frame.rows().getFirst().text());
        assertEquals(frame.miniMessage(), frame.rows().getFirst().miniMessage());
        var widths = readAdvances();
        for (var row : frame.rows()) {
            assertEquals(182, PLAIN.serialize(row.title()).chars().map(c -> widths.get((char) c)).sum());
            assertSame(row.miniMessage(), row.miniMessage());
            assertFalse(row.text().contains("+"));
        }
        assertTrue(frame.rows().getLast().text().startsWith("B17 "));
        assertThrows(UnsupportedOperationException.class, () -> frame.rows().clear());
        config.set("overflow.mode", "compact");
        config.set("overflow.show-count", false);
        var compact = new BuffHudRenderer(config, key -> Component.empty()).render(entries);
        assertEquals(1, compact.pages());
        assertEquals(1, compact.rows().size());
        assertEquals(frame.text(), compact.text());
        assertEquals(entries, compact.entries());
    }

    @Test
    void onlyOverflowChangesTieBreakingAndNeverChangesSlotPlaceholders() {
        var ordinary = new Entry("a", "", "A", 60, 1, 100, true, true, 1, "neutral");
        var expires = new Entry("b", "", "B", 10, 1, 100, true, true, 1, "beneficial");
        var hiddenClock = new Entry("c", "", "C", 5, 1, 100, false, true, 1, "beneficial");
        var harmful = new Entry("d", "", "D", 60, 1, 100, true, true, 1, "harmful");
        var pinned = new Entry("p", "", "P", 60, 1, 100, true, true, 2, "neutral");
        var ordered = List.of(pinned, ordinary, expires, hiddenClock, harmful);
        var config = new YamlConfiguration();
        config.set("hud-max-icons", 4);
        var renderer = new BuffHudRenderer(config, key -> Component.empty());
        assertEquals(ordered, renderer.render(ordered).entries());
        assertEquals(List.of(pinned, harmful, expires, ordinary), renderer.layout().rows(ordered, 1).getFirst());
        var fitting = ordered.subList(1, 5);
        assertEquals(fitting, renderer.layout().rows(fitting, 1).getFirst());
    }

    @Test
    void rejectsMalformedOverflowWithoutConfusingLegacyBossbarRotation() {
        var config = new YamlConfiguration();
        config.set("rotation-interval-ticks", 200);
        assertEquals(80, BuffHudLayout.read(config).interval());
        config.set("overflow.rotation-interval-ticks", 1);
        assertEquals(20, BuffHudLayout.read(config).interval());
        config.set("overflow.mode", "typo");
        assertThrows(InvalidConfigKeyException.class, () -> BuffHudLayout.read(config));
        config.set("overflow", "compact");
        assertThrows(InvalidConfigKeyException.class, () -> BuffHudLayout.read(config));
    }

    private static List<Entry> entries(int count) {
        List<Entry> entries = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            entries.add(new Entry("demo:" + i, "", "B" + i, 359999, 1, 100, true, false, -i, "neutral"));
        }
        return entries;
    }

    private static InputStreamReader reader(String path) {
        return new InputStreamReader(Objects.requireNonNull(BuffHudRendererTest.class.getResourceAsStream(path)),
                StandardCharsets.UTF_8);
    }

    private static Map<Character, Integer> readAdvances() throws Exception {
        Map<Character, Integer> widths = new HashMap<>();
        readFont("buff_hud", widths);
        readFont("buff_background", widths);
        return widths;
    }

    private static void readFont(String font, Map<Character, Integer> widths) throws Exception {
        try (var json = reader(ASSETS + "font/" + font + ".json")) {
            for (var element : JsonParser.parseReader(json).getAsJsonObject().getAsJsonArray("providers")) {
                JsonObject provider = element.getAsJsonObject();
                if (provider.has("advances")) {
                    provider.getAsJsonObject("advances").entrySet()
                            .forEach(e -> widths.put(e.getKey().charAt(0), e.getValue().getAsInt()));
                    continue;
                }
                String keys = provider.getAsJsonArray("chars").get(0).getAsString();
                String file = provider.get("file").getAsString().split(":")[1];
                int top = 10 - provider.get("ascent").getAsInt();
                int height = provider.get("height").getAsInt();
                assertTrue(top >= 0 && top + height <= 19, file);
                try (var input = BuffHudRendererTest.class.getResourceAsStream(ASSETS + "textures/" + file)) {
                    var image = ImageIO.read(input);
                    int cell = image.getWidth() / keys.length();
                    for (int i = 0; i < keys.length(); i++) {
                        int last = 0;
                        for (int x = 0; x < cell; x++) {
                            for (int y = 0; y < image.getHeight(); y++) {
                                if ((image.getRGB(cell * i + x, y) >>> 24) != 0) last = x + 1;
                            }
                        }
                        assertTrue(last > 0, file);
                        widths.put(keys.charAt(i), Math.round((float) last * height / image.getHeight()) + 1);
                    }
                }
            }
        }
    }
}
