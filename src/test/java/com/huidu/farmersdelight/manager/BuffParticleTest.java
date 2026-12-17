package com.huidu.farmersdelight.manager;

import com.huidu.farmersdelight.api.buff.CustomBuff;
import com.huidu.farmersdelight.api.buff.CustomBuffRegistry;
import com.huidu.farmersdelight.api.config.ConfigFileUpdater;
import com.huidu.farmersdelight.api.config.InvalidConfigKeyException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class BuffParticleTest {
    private final Random random = new Random(4758);
    private final Set<String> registrations = new HashSet<>();
    private final BuffParticleSettings defaults = BuffParticleSettings.read(new YamlConfiguration());
    private final BuffParticlePool pool = new BuffParticlePool(defaults);

    @AfterEach
    void cleanup() {
        registrations.forEach(CustomBuffRegistry::unregister);
    }

    @Test
    void upgradeAddsIndependentControlsAndPreservesOldHudAndDottedIds() throws Exception {
        var bundled = new YamlConfiguration();
        try (var reader = new InputStreamReader(getClass().getResourceAsStream("/buff-config.yml"),
                StandardCharsets.UTF_8)) {
            bundled.load(reader);
        }
        assertEquals(defaults, BuffParticleSettings.read(bundled));
        var existing = new YamlConfiguration();
        existing.loadFromString("""
                display:
                  enabled: false
                  backend: betterhud
                particles:
                  buffs:
                    demo:bright.strong:
                      color: '#000000'
                      chance: 0.5
                """);
        var registry = List.of("particles.buffs", "display.buffs", "display.styles");
        assertTrue(ConfigFileUpdater.copyMissingKeys(bundled, existing, registry) > 0);
        assertEquals(0, ConfigFileUpdater.copyMissingKeys(bundled, existing, registry));
        assertEquals("betterhud", existing.getString("display.backend"));
        assertFalse(existing.getBoolean("display.enabled"));
        var settings = BuffParticleSettings.read(existing);
        assertTrue(settings.enabled());
        assertEquals(5, settings.interval());
        assertTrue(settings.hideWhenInvisible());
        var buff = new Buff("bright.strong", 0x123456);
        assertEquals(0, settings.color(buff, 1));
        assertEquals(0.5, settings.chance(buff, 1));
        existing.set("particles.enabled", false);
        assertEquals(-1, BuffParticleSettings.read(existing).color(buff, 1));
        assertEquals(0, settings.color(buff, 1));
    }

    @Test
    void invalidControlsFailWithTheOffendingSectionAndKey() {
        for (Object value : List.of(0, -1, 1201, 1.9, 4294967297L, "NaN", "fast")) {
            rejects("particles", "interval-ticks", value);
        }
        for (Object value : List.of(1.1, -0.01, "NaN", "Infinity")) {
            rejects("particles.buffs.demo:bad", "chance", value);
        }
        rejects("particles.buffs.demo:bad", "color", "001122");
        rejects("particles.buffs.demo:bad", "color", "#notrgb");
        rejects("particles.buffs.demo:bad", "enabled", "maybe");
        rejects("particles.buffs.demo:bad", "enabledx", false);
        rejects("particles.buffs", "demo:bad", true);
        rejects("particles", "buffs", List.of("demo:bad"));
    }

    private static void rejects(String section, String key, Object value) {
        var config = new YamlConfiguration();
        config.set(section + "." + key, value);
        var exception = assertThrows(InvalidConfigKeyException.class, () -> BuffParticleSettings.read(config));
        assertEquals(key, exception.path());
        assertTrue(exception.getMessage().contains(section));
    }

    @Test
    void legacyBuffIsSilentAndHiddenEffectsCanOptInWithoutChangingTheMeter() {
        CustomBuff legacy = new CustomBuff() {
            @Override public String id() { return "demo:old"; }
            @Override public boolean isActive(Player player) { return true; }
            @Override public void remove(Player player) {}
        };
        assertEquals(-1, legacy.effectColor());
        assertEquals(-1, defaults.color(legacy, 2));
        var hidden = new Buff("hidden", -1);
        assertEquals(-1, defaults.color(hidden, 1));
        var config = new YamlConfiguration();
        config.set("particles.buffs.demo:hidden.enabled", true);
        assertEquals(hidden.effectColor(), BuffParticleSettings.read(config).color(hidden, 1));
        config.set("particles.buffs.demo:hidden.color", "#FfaA00");
        assertEquals(0xffaa00, BuffParticleSettings.read(config).color(hidden, 1));
        assertEquals(0x123456, hidden.effectColor());
        config.set("particles.buffs.demo:hidden.enabled", false);
        assertEquals(-1, BuffParticleSettings.read(config).color(hidden, 1));
    }

    @Test
    void selectsJustOneLiveColorDespiteRepeatedReportsAndBrokenNeighbors() {
        var a = new Buff("a", 0x5a32bf);
        var b = new Buff("b", 0xffe47a);
        track(a);
        track(b);
        track(new Buff("broken", 0) {
            @Override public boolean isActive(Player player) { throw new NoClassDefFoundError(); }
        });
        track(new Buff("hidden", -1));
        track(new Buff("overflow", 0x1000000));
        track(new Buff("bad_chance", 0) {
            @Override public double particleChance(int level) { return Double.NaN; }
        });
        int first = 0;
        for (int i = 0; i < 1000; i++) {
            pool.add(a.id());
            int rgb = pool.sample(null, random);
            if (rgb == 0x5a32bf) first++;
            else assertEquals(0xffe47a, rgb);
        }
        assertTrue(first > 430 && first < 570, "one vote per ID even on repeated sync");
        a.remove(null);
        assertEquals(0xffe47a, pool.sample(null, random));
        CustomBuffRegistry.unregister(b.id());
        assertEquals(-1, pool.sample(null, random));
        assertTrue(pool.isEmpty());
    }

    @Test
    void resamplesLiveLevelAndZeroStackChanceWithoutHoldingAddonInstances() {
        var effect = new Buff("stacks", 0) {
            @Override public int particleColor(int level) { return level + 100; }
            @Override public double particleChance(int level) { return level == 0 ? 1.0 / 12 : 1; }
        };
        track(effect);
        int low = 0;
        for (int i = 0; i < 1200; i++) {
            int result = pool.sample(null, random);
            if (result != -1) {
                assertEquals(100, result);
                low++;
            }
        }
        assertTrue(low > 60 && low < 140);
        effect.level = 4;
        assertEquals(104, pool.sample(null, random));
        CustomBuffRegistry.register(new Buff("stacks", 0xffffff));
        assertEquals(0xffffff, pool.sample(null, random));
    }

    @Test
    void aMissDoesNotRerollAnotherBuff() {
        track(new Buff("reduced", 0x101010) {
            @Override public double particleChance(int level) { return 0.5; }
        });
        track(new Buff("normal", 0xff0000));
        int misses = 0;
        for (int i = 0; i < 1000; i++) if (pool.sample(null, random) == -1) misses++;
        assertTrue(misses > 190 && misses < 310);
    }

    private void track(Buff buff) {
        registrations.add(buff.id());
        CustomBuffRegistry.register(buff);
        pool.add(buff.id());
    }

    private static class Buff implements CustomBuff {
        private final String name;
        private final int color;
        private boolean present = true;
        int level;

        Buff(String name, int color) {
            this.name = name;
            this.color = color;
        }

        @Override public String id() { return "demo:" + name; }
        @Override public boolean isActive(Player player) { return present; }
        @Override public void remove(Player player) { present = false; }
        @Override public int level(Player player) { return level; }
        @Override public int effectColor() { return 0x123456; }
        @Override public int particleColor(int level) { return color; }
    }
}
