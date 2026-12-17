package com.huidu.farmersdelight.compat;

import com.huidu.farmersdelight.manager.BuffHudSnapshot;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.OfflinePlayer;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class BuffHudPlaceholdersTest {
    private final UUID id = UUID.randomUUID();
    private final OfflinePlayer offline = (OfflinePlayer) Proxy.newProxyInstance(
            OfflinePlayer.class.getClassLoader(), new Class<?>[]{OfflinePlayer.class}, (proxy, method, args) -> {
                if ("getUniqueId".equals(method.getName())) return id;
                throw new AssertionError("HUD lookup touched a live player method: " + method);
            });
    private final BuffHudSnapshot frame = new BuffHudSnapshot(List.of(
            new BuffHudSnapshot.Entry("demo:sweet_heart", "default:emoji_heart", "Sweet Heart",
                    3661, 2, 57, false, true, 20, "beneficial"),
            new BuffHudSnapshot.Entry("demo:comfort", "", "Comfort",
                    9, 1, 4, true, false, 10, "beneficial")),
            "Sweet Heart  Comfort", Component.text("Hearts", NamedTextColor.RED));

    @Test
    void readsOnePublishedFrameByUuidForEachHudRequest() {
        assertEquals("Sweet Heart  Comfort", value("buff_hud"));
        assertEquals(frame.miniMessage(), value("buff_hud_mini"));
        assertNotEquals(frame.text(), value("buff_hud_mini"));
        assertEquals("2", value("buff_hud_count"));
        assertEquals("1", value("buff_hud_page"));
        assertEquals("1", value("buff_hud_pages"));
        assertEquals("1", value("buff_hud_rows"));
        assertEquals(frame.text(), value("buff_hud_row_1"));
        assertEquals(frame.miniMessage(), value("buff_hud_row_1_mini"));
    }

    @Test
    void oneBasedSlotsExposeRawValuesAndTheDisplayFlagsSeparately() {
        assertEquals("demo:sweet_heart", value("buff_hud_slot_1_id"));
        assertEquals("default:emoji_heart", value("buff_hud_slot_1_icon"));
        assertEquals("Sweet Heart", value("buff_hud_slot_1_name"));
        assertEquals("3661", value("buff_hud_slot_1_time"));
        assertEquals("1:01:01", value("buff_hud_slot_1_time_fmt"));
        assertEquals("2", value("buff_hud_slot_1_level"));
        assertEquals("57", value("buff_hud_slot_1_progress"));
        assertEquals("0", value("buff_hud_slot_1_show_duration"));
        assertEquals("1", value("buff_hud_slot_1_show_amplifier"));
        assertEquals("Comfort", value("buff_hud_slot_2_name"));
        assertEquals("0:09", value("buff_hud_slot_2_time_fmt"));
        assertEquals("1", value("buff_hud_slot_2_show_duration"));
        assertEquals("0", value("buff_hud_slot_2_show_amplifier"));
    }

    @Test
    void missingFramesAndOutOfRangeSlotsHaveStableDefaults() {
        BuffHudSnapshot empty = new BuffHudSnapshot(List.of(), "", Component.empty());
        assertEquals("", BuffHudPlaceholders.resolve(null, "buff_hud", uuid -> fail("no viewer")));
        assertEquals("", BuffHudPlaceholders.resolve(offline, "buff_hud_mini", uuid -> null));
        assertEquals("0", BuffHudPlaceholders.resolve(offline, "buff_hud_count", uuid -> null));
        assertEquals("0", BuffHudPlaceholders.resolve(offline, "buff_hud_slot_1_time", uuid -> null));
        assertEquals("0", BuffHudPlaceholders.resolve(offline, "buff_hud_count", uuid -> empty));
        for (var key : List.of("buff_hud_rows", "buff_hud_page", "buff_hud_pages")) {
            assertEquals("0", BuffHudPlaceholders.resolve(offline, key, uuid -> empty));
            assertEquals("0", BuffHudPlaceholders.resolve(offline, key, uuid -> null));
        }
        assertEquals("", value("buff_hud_row_0"));
        assertEquals("", value("buff_hud_row_2_mini"));
        assertEquals("", value("buff_hud_row_9999999999999999"));
        assertEquals("", BuffHudPlaceholders.resolve(offline, "buff_hud_slot_1_id", uuid -> empty));
        assertEquals("", value("buff_hud_slot_0_name"));
        assertEquals("", value("buff_hud_slot_3_icon"));
        assertEquals("0:00", value("buff_hud_slot_3_time_fmt"));
        assertEquals("0", value("buff_hud_slot_3_level"));
        assertEquals("0", value("buff_hud_slot_9999999999999999999999_progress"));
    }

    @Test
    void unrelatedKeysFallThroughToLegacyBuffLookup() {
        assertNull(value("buff_slot_1_name"));
        assertNull(value("buff_hud_sweet_heart_level"));
        assertNull(value("buff_hud_slot_carrot_name"));
        assertNull(value("buff_hud_slot_1_active"));
        assertNull(value("buff_hud_row_1_name"));
    }

    private String value(String key) {
        AtomicInteger calls = new AtomicInteger();
        String value = BuffHudPlaceholders.resolve(offline, key, uuid -> {
            assertEquals(id, uuid);
            calls.incrementAndGet();
            return frame;
        });
        assertEquals(1, calls.get());
        return value;
    }
}
