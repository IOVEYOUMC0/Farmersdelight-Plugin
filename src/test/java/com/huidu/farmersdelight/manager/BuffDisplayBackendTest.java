package com.huidu.farmersdelight.manager;

import com.huidu.farmersdelight.api.config.InvalidConfigKeyException;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BuffDisplayBackendTest {

    @Test
    void parsesOptionalDisplayBackends() {
        assertEquals(BuffBossbarManager.Backend.ICON_HUD,
                BuffBossbarManager.Backend.parse("icon_hud"));
        assertEquals(BuffBossbarManager.Backend.BOSSBAR,
                BuffBossbarManager.Backend.parse("bossbar"));
        assertEquals(BuffBossbarManager.Backend.BETTERHUD,
                BuffBossbarManager.Backend.parse("betterhud"));
        assertEquals(BuffBossbarManager.Backend.EXTERNAL,
                BuffBossbarManager.Backend.parse("external"));
        for (var alias : List.of("MythicHUD", "Custom-Nameplates", "CustomNameplates")) {
            assertEquals(BuffBossbarManager.Backend.EXTERNAL, BuffBossbarManager.Backend.parse(alias));
        }
        assertEquals(BuffBossbarManager.Backend.NONE,
                BuffBossbarManager.Backend.parse("none"));
    }

    @Test
    void rejectsInvalidDisplayBeforeApplyingConfiguration() {
        var root = new YamlConfiguration();
        root.set("display", false);
        assertThrows(InvalidConfigKeyException.class, () -> BuffBossbarManager.validateHudConfig(root));
        var display = root.createSection("display");
        display.set("backend", "external");
        display.set("overflow.mode", "old-mode");
        assertThrows(InvalidConfigKeyException.class, () -> BuffBossbarManager.validateHudConfig(root));
        display.set("overflow.mode", "multiple_rows");
        assertDoesNotThrow(() -> BuffBossbarManager.validateHudConfig(root));
        display.set("background", false);
        assertEquals("background", assertThrows(InvalidConfigKeyException.class,
                () -> BuffBossbarManager.validateHudConfig(root)).path());
        var background = display.createSection("background");
        for (Object opacity : List.of(-25, 26, 50.1, 125, "NaN")) {
            background.set("icon-opacity", opacity);
            var invalid = assertThrows(InvalidConfigKeyException.class, () -> BuffBossbarManager.validateHudConfig(root));
            assertEquals("icon-opacity", invalid.path());
            assertTrue(invalid.getMessage().contains("display.background"));
        }
        background.set("icon-opacity", 0);
        background.set("harmful-border-color", "red");
        assertEquals("harmful-border-color", assertThrows(InvalidConfigKeyException.class,
                () -> BuffBossbarManager.validateHudConfig(root)).path());
        background.set("harmful-border-color", "#990000");
        background.set("bossbar-color", "invisible");
        assertEquals("bossbar-color", assertThrows(InvalidConfigKeyException.class,
                () -> BuffBossbarManager.validateHudConfig(root)).path());
        background.set("bossbar-color", "yellow");
        assertDoesNotThrow(() -> BuffBossbarManager.validateHudConfig(root));
    }

    @Test
    void rowUpdatesReuseBarsAndRemoveOnlyTheExcessOnes() {
        var control = BossBar.bossBar(Component.text("control"), 1F, BossBar.Color.BLUE, BossBar.Overlay.PROGRESS);
        var visible = new ArrayList<>(List.of(control));
        var operations = new ArrayList<String>();
        var player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> {
                    operations.add(method.getName());
                    switch (method.getName()) {
                        case "showBossBar" -> visible.add((BossBar) args[0]);
                        case "hideBossBar" -> assertTrue(visible.remove(args[0]));
                        default -> throw new AssertionError(method);
                    }
                    return null;
                });
        var bars = new ArrayList<BossBar>();
        var a = new BuffHudSnapshot.Row("a", Component.text("a"));
        var b = new BuffHudSnapshot.Row("b", Component.text("b"));
        BuffBossbarManager.syncHudRows(player, bars, List.of(a, b), BossBar.Color.WHITE);
        var first = bars.getFirst();
        assertEquals(BossBar.Color.WHITE, first.color());
        BuffBossbarManager.syncHudRows(player, bars, List.of(a, b), BossBar.Color.YELLOW);
        assertEquals(BossBar.Color.YELLOW, first.color());
        assertEquals(BossBar.Color.YELLOW, bars.getLast().color());
        assertEquals(BossBar.Color.BLUE, control.color());
        BuffBossbarManager.syncHudRows(player, bars, List.of(b), BossBar.Color.YELLOW);
        assertEquals(List.of(control, first), visible);
        assertSame(first, bars.getFirst());
        assertEquals(b.title(), first.name());
        BuffBossbarManager.syncHudRows(player, bars, List.of(), BossBar.Color.YELLOW);
        assertEquals(List.of(control), visible);
        assertEquals(List.of("showBossBar", "showBossBar", "hideBossBar", "hideBossBar"), operations);
    }

    @Test
    void unknownBackendKeepsExistingBossbarBehavior() {
        assertEquals(BuffBossbarManager.Backend.BOSSBAR,
                BuffBossbarManager.Backend.parse("unknown"));
        assertEquals(BuffBossbarManager.Backend.BOSSBAR,
                BuffBossbarManager.Backend.parse(null));
    }
}
