package com.huidu.farmersdelight.manager;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.buff.CustomBuff;
import com.huidu.farmersdelight.api.buff.BuffDisplaySettings;
import com.huidu.farmersdelight.api.buff.CustomBuffRegistry;
import com.huidu.farmersdelight.api.config.ConfigSectionReader;
import com.huidu.farmersdelight.api.config.InvalidConfigKeyException;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.util.compat.CraftEnginePackets;
import com.huidu.farmersdelight.util.scheduler.PluginTask;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class BuffBossbarManager implements Listener {

    public enum LayoutMode {
        STACKED, ROTATING, COMBINED;

        static LayoutMode parse(String s) {
            if (s == null) return STACKED;
            String norm = s.trim().toLowerCase(Locale.ROOT);
            return switch (norm) {
                case "rotating", "rotate", "cycle" -> ROTATING;
                case "combined", "single", "compact" -> COMBINED;
                default -> STACKED;
            };
        }
    }

    public enum Backend {
        ICON_HUD, BOSSBAR, EXTERNAL, BETTERHUD, NONE;

        static Backend parse(String value) {
            if (value == null) return BOSSBAR;
            return switch (value.trim().toLowerCase(Locale.ROOT).replace('-', '_')) {
                case "icon_hud", "icon" -> ICON_HUD;
                case "external", "mythichud", "mythic_hud", "custom_nameplates", "customnameplates" -> EXTERNAL;
                case "betterhud", "better_hud" -> BETTERHUD;
                case "none", "off", "disabled" -> NONE;
                default -> BOSSBAR;
            };
        }
    }

    public enum Channel {
        BOSSBAR, ACTIONBAR, TAB_FOOTER;

        static Channel parse(String s) {
            if (s == null) return null;
            return switch (s.trim().toLowerCase(Locale.ROOT).replace('-', '_')) {
                case "bossbar", "boss_bar", "boss", "bar" -> BOSSBAR;
                case "actionbar", "action_bar", "action" -> ACTIONBAR;
                case "tab_footer", "tabfooter", "tab_list", "tablist", "footer", "tab" -> TAB_FOOTER;
                default -> null;
            };
        }
    }

    // Quantization step count for the bar's progress value. Feeders compute progress as
    // remaining/initial, so the raw float changes on every feed tick and the snapshot compare below
    // never absorbs it — each change becomes one boss-event packet, most of them moving the bar by
    // less than a pixel. The vanilla boss bar texture is ~182px wide, so rounding to 1/128 is below
    // the visible resolution while collapsing the majority of those packets into no-ops. Applied here
    // rather than in the feeds: this is the single choke point every addon's bar passes through.
    private static final int PROGRESS_STEPS = 128;
    private static final long ICON_HUD_REFRESH_TICKS = 20L;

    private final FarmersDelightPlugin plugin;
    private final Map<UUID, PlayerBars> players = new ConcurrentHashMap<>();
    // Display switch (display.enabled in buff-config.yml): silences every channel while the effects themselves keep
    // running and ticking.
    private volatile boolean enabled = true;
    // The volatile buff-config enabled snapshot controls display updates across reload, tick and addon threads.
    private volatile boolean systemEnabled = true;
    private volatile Backend backend = Backend.BOSSBAR;
    private volatile LayoutMode layoutMode = LayoutMode.STACKED;
    private volatile Map<String, DisplayOverride> displayOverrides = Map.of();
    private volatile long rotationIntervalTicks = 80L;
    // Action bar messages fade after ~3s, so the rotation tick re-sends them this often when the
    // ACTIONBAR channel is active. Boss bar / tab footer persist and need no refresh.
    private volatile long actionbarRefreshTicks = 30L;
    // Enabled render channels. EnumSet, replaced wholesale on reload (never mutated in place) so readers
    // see a consistent snapshot. Defaults to BOSSBAR to preserve pre-channels behaviour.
    private volatile Set<Channel> channels = EnumSet.of(Channel.BOSSBAR);
    // Joins the buff titles on the action bar line. Configurable so admins can widen/narrow the gap.
    private volatile Component actionbarSeparator = Component.text("   ");
    private volatile PluginTask tickTask;
    private volatile long currentTick;
    private volatile boolean started;
    private volatile BuffHudRenderer hudRenderer = new BuffHudRenderer(null);

    // Active manager for the BuffBossbar API facade: a single volatile read instead of the
    // getInstance() -> getter chain, and (unlike the plugin's non-volatile field) a safely published
    // reference for addon threads. Set in start(), identity-cleared in stop().
    private static volatile BuffBossbarManager active;

    public static BuffBossbarManager active() {
        return active;
    }

    public BuffBossbarManager(FarmersDelightPlugin plugin) {
        this.plugin = plugin;
    }

    /** Reject invalid layouts before config assembly publishes the buff system switches. */
    public static void validateHudConfig(ConfigurationSection root) {
        if (root.isSet("display") && !root.isConfigurationSection("display")) {
            throw new InvalidConfigKeyException(root, "display", root.get("display"), "a section", null);
        }
        BuffHudLayout.read(root.getConfigurationSection("display"));
        BuffHudBackground.read(root.getConfigurationSection("display"));
    }

    public void applyConfig(ConfigurationSection section, boolean systemEnabled) {
        BuffHudRenderer nextRenderer = new BuffHudRenderer(section);
        Set<Channel> oldChannels = this.channels;
        Backend oldBackend = this.backend;
        boolean nextEnabled = section == null || ConfigSectionReader.optionalBoolean(section, "enabled", true);
        Backend nextBackend = section == null ? Backend.ICON_HUD
                : Backend.parse(ConfigSectionReader.optionalString(section, "backend", "icon_hud"));
        LayoutMode nextLayout = section == null ? LayoutMode.STACKED
                : LayoutMode.parse(ConfigSectionReader.optionalString(section, "layout-mode", "stacked"));
        var overrides = section == null ? Map.<String, DisplayOverride>of()
                : readDisplayOverrides(section.getConfigurationSection("buffs"));
        long rotation = section == null ? 80L : ConfigSectionReader.optionalLong(section, "rotation-interval-ticks", 80L);
        long refresh = section == null ? 30L : ConfigSectionReader.optionalLong(section, "actionbar-refresh-ticks", 30L);
        Set<Channel> selected = nextBackend != Backend.BOSSBAR ? Set.of()
                : parseChannels(section == null ? null : ConfigSectionReader.optionalStringList(section, "channels"));
        String separator = section == null ? "   " : ConfigSectionReader.optionalString(section, "actionbar-separator", "   ");

        // Stop feeds until the previous backend has detached its bars and the next settings are complete.
        enabled = false;
        if (oldBackend != nextBackend || !systemEnabled || !nextEnabled) hideAndClearAll(oldChannels);
        this.systemEnabled = systemEnabled;
        backend = nextBackend;
        layoutMode = nextLayout;
        displayOverrides = overrides;
        rotationIntervalTicks = Math.max(20L, rotation);
        actionbarRefreshTicks = Math.max(1L, refresh);
        channels = selected;
        actionbarSeparator = Component.text(separator);
        hudRenderer = nextRenderer;
        enabled = nextEnabled;
        if (!started || !renderingEnabled() || usesHud()) {
            if (started && usesHud()) refreshOnlineRegisteredBuffs();
            ensureTickTask();
            return;
        }
        Set<Channel> newChannels = this.channels;
        for (Map.Entry<UUID, PlayerBars> entry : players.entrySet()) {
            Player p = Bukkit.getPlayer(entry.getKey());
            if (p != null) {
                PlayerBars state = entry.getValue();
                dispatchToPlayer(p, () -> {
                    if (!p.isOnline() || hudRenderer != nextRenderer || players.get(entry.getKey()) != state) return;
                    // Every other render caller holds the per-player state monitor; this reload path must too,
                    // else a concurrent per-tick update() (state.bars.put) races the LinkedHashMap iteration -> CME.
                    synchronized (state) {
                        clearDroppedChannels(p, state, oldChannels, newChannels);
                        render(p, state);
                    }
                });
            }
        }
        if (usesCombinedDisplay()) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                refreshRegisteredBuffs(player);
            }
        }
        ensureTickTask();
    }

    private static Set<Channel> parseChannels(List<String> raw) {
        EnumSet<Channel> parsed = EnumSet.noneOf(Channel.class);
        if (raw != null) {
            for (String s : raw) {
                Channel c = Channel.parse(s);
                if (c != null) parsed.add(c);
            }
        }
        // Empty / missing / all-unknown -> boss bar, preserving the pre-channels default.
        return parsed.isEmpty() ? EnumSet.of(Channel.BOSSBAR) : parsed;
    }

    private void clearDroppedChannels(Player player, PlayerBars state,
                                      Set<Channel> oldCh, Set<Channel> newCh) {
        if (oldCh.contains(Channel.BOSSBAR) && !newCh.contains(Channel.BOSSBAR)) {
            hideBossbars(player, state);
        }
        if (oldCh.contains(Channel.ACTIONBAR) && !newCh.contains(Channel.ACTIONBAR)) {
            player.sendActionBar(Component.empty());
        }
        if (oldCh.contains(Channel.TAB_FOOTER) && !newCh.contains(Channel.TAB_FOOTER)) {
            player.sendPlayerListFooter(Component.empty());
        }
    }

    public void start() {
        started = true;
        active = this;
        refreshOnlineRegisteredBuffs();
        ensureTickTask();
    }

    public void stop() {
        started = false;
        if (active == this) {
            active = null;
        }
        ensureTickTask();
        hideAndClearAll(channels);
    }

    private synchronized void ensureTickTask() {
        // The tick drives boss bar rotation AND the action bar's periodic re-send. Stacked boss bar and
        // the tab footer both persist without a tick, so neither keeps the task alive on its own.
        // No player has any tracked bar: nothing to rotate or re-send, so the task must not run either —
        // update() re-arms it the moment the first bar appears.
        boolean want = started && renderingEnabled()
                && !players.isEmpty()
                && (usesCombinedDisplay()
                    || (channels.contains(Channel.BOSSBAR) && layoutMode == LayoutMode.ROTATING)
                    || channels.contains(Channel.ACTIONBAR));
        if (want && tickTask == null) {
            tickTask = plugin.scheduler().runRepeating(this::tick, 1L, 1L);
        } else if (!want && tickTask != null) {
            tickTask.cancel();
            tickTask = null;
        }
    }

    private boolean renderingEnabled() {
        return systemEnabled && enabled && backend != Backend.NONE;
    }

    public boolean isEnabled() {
        return renderingEnabled();
    }

    public void update(Plugin owner, Player player, NamespacedKey key,
                       Component title, float progress,
                       BossBar.Color color, BossBar.Overlay overlay) {
        if (!started || !renderingEnabled() || player == null || key == null) return;
        BuffHudRenderer generation = hudRenderer;
        dispatchToPlayer(player, () -> {
            if (!started || !renderingEnabled() || generation != hudRenderer || !player.isOnline()) return;
            if (usesHud()) {
                String id = key.toString();
                CustomBuff buff = CustomBuffRegistry.byId(id);
                if (buff == null || !displaySettings(buff).visible()) return;
                PlayerBars state = players.computeIfAbsent(player.getUniqueId(), ignored -> new PlayerBars());
                if (state.hud.feed(id, clamp(progress), currentTick)) refreshHud(player, state, generation);
            } else if (backend == Backend.BOSSBAR) {
                updateOnPlayer(owner, player, key, title, progress, color, overlay);
            }
        });
    }

    public BuffHudSnapshot hudSnapshot(UUID playerId) {
        if (playerId == null || !started || !usesHud()) return BuffHudSnapshot.EMPTY;
        PlayerBars state = players.get(playerId);
        return state == null ? BuffHudSnapshot.EMPTY : state.hud.snapshot();
    }

    public void refreshRegisteredBuffs(Player player) {
        if (!usesCombinedDisplay() || player == null) return;
        BuffHudRenderer generation = hudRenderer;
        dispatchToPlayer(player, () -> {
            if (started && generation == hudRenderer) refreshRegisteredBuffsOnPlayer(player);
        });
    }

    public void refreshOnlineRegisteredBuffs() {
        if (!usesCombinedDisplay()) return;
        for (Player player : Bukkit.getOnlinePlayers()) {
            refreshRegisteredBuffs(player);
        }
    }

    /** CE can reassign font characters even when a permanent effect's ID and duration stay the same. */
    public void refreshHudGlyphs() {
        if (!started || !usesHud()) return;
        hudRenderer.invalidateGlyphs();
        refreshOnlineRegisteredBuffs();
    }

    private void refreshHud(Player player, PlayerBars state, BuffHudRenderer generation) {
        UUID id = player.getUniqueId();
        if (!started || !usesHud() || generation != hudRenderer || players.get(id) != state) return;
        boolean firstFrame = state.hud.snapshot().entries().isEmpty();
        // Bedrock cannot reliably overlay Java's negative advances, frames and bitmap clocks.
        boolean bedrock = backend == Backend.ICON_HUD && CraftEnginePackets.hasBedrockExtension(player);
        BuffHudSnapshot frame = state.hud.refresh(player, CustomBuffRegistry.all(), this::displaySettings,
                generation, currentTick, bedrock ? I18n.getPlayerLocale(player) : null);
        synchronized (state) {
            if (!started || !usesHud() || generation != hudRenderer || players.get(id) != state) return;
            if (frame.entries().isEmpty()) {
                clearHudRows(player, state.hudBars);
                players.remove(id, state);
                return;
            }
            // External backends publish the same snapshot but never touch any display channel.
            if (backend == Backend.ICON_HUD) {
                syncHudRows(player, state.hudBars, frame.rows(), generation.background().barColor(), bedrock);
            }
        }
        // Pair a first frame with the idle tick's locked cancellation, even if its old task is still visible.
        if (firstFrame) ensureTickTask();
    }

    private static void clearHudRows(Player player, List<BossBar> bars) {
        while (!bars.isEmpty()) player.hideBossBar(bars.removeLast());
    }

    static void syncHudRows(Player player, List<BossBar> bars, List<BuffHudSnapshot.Row> rows, BossBar.Color color,
                            boolean bedrock) {
        while (bars.size() > rows.size()) player.hideBossBar(bars.removeLast());
        for (int i = 0; i < rows.size(); i++) {
            BuffHudSnapshot.Row row = rows.get(i);
            Component title = bedrock ? Component.text(row.text()) : row.title();
            float progress = bedrock ? row.progress() : 0F;
            if (i == bars.size()) {
                BossBar bar = BossBar.bossBar(title, progress, color, BossBar.Overlay.PROGRESS);
                player.showBossBar(bar);
                bars.add(bar);
            } else {
                BossBar bar = bars.get(i);
                if (bar.color() != color) bar.color(color);
                if (!bar.name().equals(title)) bar.name(title);
                if (bar.progress() != progress) bar.progress(progress);
            }
        }
    }

    private void refreshRegisteredBuffsOnPlayer(Player player) {
        if (!usesCombinedDisplay() || !player.isOnline()) return;
        if (usesHud()) {
            BuffHudRenderer generation = hudRenderer;
            PlayerBars state = players.computeIfAbsent(player.getUniqueId(), ignored -> new PlayerBars());
            refreshHud(player, state, generation);
            return;
        }
        List<CustomBuff> registered = CustomBuffRegistry.all().stream()
                .filter(buff -> displaySettings(buff).visible())
                .sorted((left, right) -> {
                    int priority = Integer.compare(displaySettings(right).priority(), displaySettings(left).priority());
                    return priority != 0 ? priority : left.id().compareTo(right.id());
                })
                .toList();
        List<CustomBuff> active = new java.util.ArrayList<>();
        for (CustomBuff buff : registered) {
            try {
                if (buff.isActive(player)) active.add(buff);
            } catch (RuntimeException | LinkageError ignored) {
                // Skip a failing addon so the other registered buffs can still be synchronized.
            }
        }
        UUID id = player.getUniqueId();
        PlayerBars state = players.get(id);
        if (active.isEmpty() && state == null) return;
        boolean wasEmpty = players.isEmpty();
        if (state == null) {
            state = players.computeIfAbsent(id, ignored -> new PlayerBars());
        }
        synchronized (state) {
            Set<NamespacedKey> nextKeys = new java.util.HashSet<>();
            for (CustomBuff buff : active) {
                NamespacedKey key = NamespacedKey.fromString(buff.id());
                if (key == null) continue;
                int seconds;
                int level;
                try {
                    seconds = Math.max(0, buff.remainingSeconds(player));
                    level = Math.max(0, buff.level(player));
                } catch (RuntimeException | LinkageError ignored) {
                    continue;
                }
                nextKeys.add(key);
                Component name = buff.nameKey().isEmpty()
                        ? Component.text(buff.id())
                        : com.huidu.farmersdelight.api.text.FarmersDelightText.translatable(buff.nameKey());
                BuffDisplaySettings display = displaySettings(buff);
                float progress = Math.min(1F, seconds / 300F);
                Component title = name.append(Component.text(" "
                        + com.huidu.farmersdelight.api.text.FarmersDelightText.formatDuration(seconds)));
                float clamped = quantize(clamp(progress));
                BossBar.Color color = colorFor(display.category());
                BossBar.Overlay overlay = BossBar.Overlay.PROGRESS;
                BossBar bar = state.bars.get(key);
                BarSnapshot previous = state.snapshots.get(key);
                if (bar == null) {
                    state.bars.put(key, BossBar.bossBar(title, clamped, color, overlay));
                    state.snapshots.put(key, new BarSnapshot(title, clamped, color, overlay));
                } else if (previous == null || !previous.matches(title, clamped, color, overlay)) {
                    bar.name(title);
                    bar.progress(clamped);
                    bar.color(color);
                    bar.overlay(overlay);
                    state.snapshots.put(key, new BarSnapshot(title, clamped, color, overlay));
                }
            }
            for (NamespacedKey oldKey : new java.util.HashSet<>(state.iconHudKeys)) {
                if (!nextKeys.contains(oldKey)) {
                    state.bars.remove(oldKey);
                    state.snapshots.remove(oldKey);
                }
            }
            state.iconHudKeys.clear();
            state.iconHudKeys.addAll(nextKeys);
            render(player, state);
        }
        if (wasEmpty) ensureTickTask();
    }

    private static BossBar.Color colorFor(String category) {
        return switch (category) {
            case "harmful" -> BossBar.Color.RED;
            case "neutral" -> BossBar.Color.WHITE;
            default -> BossBar.Color.GREEN;
        };
    }

    private boolean usesCombinedDisplay() {
        return usesHud() || renderingEnabled() && backend == Backend.BOSSBAR && layoutMode == LayoutMode.COMBINED;
    }

    private boolean usesHud() {
        return renderingEnabled() && (backend == Backend.ICON_HUD || backend == Backend.EXTERNAL || backend == Backend.BETTERHUD);
    }

    public static String localizedName(CustomBuff buff, String locale) {
        try {
            String key = buff.nameKey();
            if (key != null && !key.isBlank()) {
                String translated = BuffHudTracker.plainName(I18n.get(key, locale));
                if (!translated.isBlank() && !translated.equals(key)) return translated;
                String packed = BuffHudTracker.plainName(BuffPackNames.lookup(buff, key, locale));
                if (!packed.isBlank() && !packed.equals(key)) return packed;
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Registration can outlive an addon's translation provider.
        }
        return buff.id();
    }

    public BuffDisplaySettings displaySettings(CustomBuff buff) {
        try {
            BuffDisplaySettings settings = buff.display();
            if (settings == null) settings = BuffDisplaySettings.DEFAULT;
            DisplayOverride override = displayOverrides.get(buff.id());
            return override == null ? settings : override.apply(settings);
        } catch (RuntimeException | LinkageError ignored) {
            return BuffDisplaySettings.DEFAULT;
        }
    }

    private static Map<String, DisplayOverride> readDisplayOverrides(ConfigurationSection section) {
        if (section == null) return Map.of();
        Map<String, DisplayOverride> overrides = new LinkedHashMap<>();
        for (String id : section.getKeys(false)) {
            ConfigurationSection entry = section.getConfigurationSection(id);
            if (entry == null) continue;
            overrides.put(id, new DisplayOverride(
                    entry.contains("icon") ? ConfigSectionReader.optionalString(entry, "icon", "") : null,
                    entry.contains("priority") ? ConfigSectionReader.optionalInt(entry, "priority", 0) : null,
                    entry.contains("show-duration") ? ConfigSectionReader.optionalBoolean(entry, "show-duration", true) : null,
                    entry.contains("show-amplifier") ? ConfigSectionReader.optionalBoolean(entry, "show-amplifier", false) : null,
                    entry.contains("category") ? ConfigSectionReader.optionalString(entry, "category", "beneficial") : null,
                    entry.contains("visible") ? ConfigSectionReader.optionalBoolean(entry, "visible", true) : null));
        }
        return Map.copyOf(overrides);
    }

    private record DisplayOverride(
            String icon,
            Integer priority,
            Boolean showDuration,
            Boolean showAmplifier,
            String category,
            Boolean visible
    ) {
        BuffDisplaySettings apply(BuffDisplaySettings base) {
            return new BuffDisplaySettings(
                    icon == null ? base.icon() : icon,
                    priority == null ? base.priority() : priority,
                    showDuration == null ? base.showDuration() : showDuration,
                    showAmplifier == null ? base.showAmplifier() : showAmplifier,
                    category == null ? base.category() : category,
                    visible == null ? base.visible() : visible);
        }
    }

    private void updateOnPlayer(Plugin owner, Player player, NamespacedKey key,
                                Component title, float progress,
                                BossBar.Color color, BossBar.Overlay overlay) {
        if (!renderingEnabled() || !player.isOnline()) return;
        float clamped = quantize(clamp(progress));
        BossBar.Color c = color == null ? BossBar.Color.WHITE : color;
        BossBar.Overlay o = overlay == null ? BossBar.Overlay.PROGRESS : overlay;
        Component t = title == null ? Component.empty() : title;

        UUID id = player.getUniqueId();
        boolean wasEmpty = players.isEmpty();
        // Synchronize on the per-player state so two addons updating the same player don't race on
        // bars.put / showBossBar ordering. Cross-player updates remain parallel.
        PlayerBars state = players.computeIfAbsent(id, k -> new PlayerBars());
        synchronized (state) {
            BossBar bar = state.bars.get(key);
            if (bar == null) {
                bar = BossBar.bossBar(t, clamped, c, o);
                state.bars.put(key, bar);
                state.snapshots.put(key, new BarSnapshot(t, clamped, c, o));
                // A new buff appeared: render every enabled channel. For an EXISTING bar the boss bar
                // auto-propagates its Adventure mutation without a re-show packet (see the else branch),
                // but the action bar / tab footer are push-only and must be rebuilt on every change.
                render(player, state);
            } else {
                BarSnapshot last = state.snapshots.get(key);
                if (last != null && last.matches(t, clamped, c, o)) {
                    return;
                }
                bar.name(t);
                bar.progress(clamped);
                bar.color(c);
                bar.overlay(o);
                state.snapshots.put(key, new BarSnapshot(t, clamped, c, o));
                if (layoutMode == LayoutMode.COMBINED) {
                    render(player, state);
                } else {
                    // Boss bar already mutated in place above; refresh the push-only channels with the new text.
                    renderAuxiliary(player, state);
                }
            }
        }
        // First bar of the session: the tick task may have self-cancelled while nobody had a bar;
        // re-arm it now that there is something to rotate / re-send. Idempotent, so a racing second
        // update() just re-checks the same state.
        if (wasEmpty) {
            ensureTickTask();
        }
    }

    public void hide(Plugin owner, Player player, NamespacedKey key) {
        if (player == null || key == null) return;
        PlayerBars state = players.get(player.getUniqueId());
        if (state == null) return;
        BuffHudRenderer generation = hudRenderer;
        dispatchToPlayer(player, () -> {
            if (!started || !renderingEnabled() || generation != hudRenderer || players.get(player.getUniqueId()) != state) return;
            if (usesHud()) {
                if (state.hud.hide(key.toString()) && player.isOnline()) refreshHud(player, state, generation);
            } else if (backend == Backend.BOSSBAR) {
                hideOnPlayer(player, key, state);
            }
        });
    }

    private void hideOnPlayer(Player player, NamespacedKey key, PlayerBars state) {
        BossBar removed;
        synchronized (state) {
            removed = state.bars.remove(key);
            if (removed == null) {
                // Hot path for the BAC bossbar feed: every tick it calls hide() for inactive buffs,
                // most of which were never shown for this player. Early-return before resyncing
                // anything — nothing changed, no point re-issuing packets.
                return;
            }
            state.snapshots.remove(key);
            if (key.equals(state.currentVisible)) {
                state.currentVisible = null;
            }
        }
        if (player.isOnline()) {
            player.hideBossBar(removed);
            // Re-render: the boss bar re-shows the survivors, and the push-only channels rebuild from
            // the remaining buffs (or clear themselves when this was the last active one).
            synchronized (state) {
                render(player, state);
            }
        }
        // NOTE: do NOT players.remove(id, state) when emptied: a concurrent update() can computeIfAbsent the same
        // state object and add a bar right after the sync block, and the identity-based remove would drop that
        // non-empty state, orphaning the new bar. The empty PlayerBars is ~64 bytes, cleaned on PlayerQuit, and the
        // rotation tick early-skips empty bars.
    }

    public void hideAll(Plugin owner, Player player) {
        if (player == null) return;
        PlayerBars state = players.get(player.getUniqueId());
        if (state == null) return;
        Set<Channel> previous = channels;
        dispatchToPlayer(player, () -> {
            if (players.remove(player.getUniqueId(), state)) hideAllOnPlayer(player, state, previous);
        });
    }

    private void hideAllOnPlayer(Player player, PlayerBars state, Set<Channel> previous) {
        if (!player.isOnline()) return;
        synchronized (state) {
            hideBossbars(player, state);
        }
        if (previous.contains(Channel.ACTIONBAR)) player.sendActionBar(Component.empty());
        if (previous.contains(Channel.TAB_FOOTER)) player.sendPlayerListFooter(Component.empty());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        PlayerBars state = players.remove(event.getPlayer().getUniqueId());
        if (state == null) return;
        Player player = event.getPlayer();
        synchronized (state) {
            hideBossbars(player, state);
        }
    }

    private void hideAndClearAll(Set<Channel> previous) {
        // Per-player isolation: on Folia the plugin is already disabled when onDisable runs, so the entity
        // scheduler can refuse every task. One refusal must not leave the rest of the map uncleared (a
        // leftover entry keeps the tick task armed and the client-side bar visible until the player rejoins).
        for (Map.Entry<UUID, PlayerBars> entry : players.entrySet()) {
            PlayerBars state = entry.getValue();
            if (!players.remove(entry.getKey(), state)) continue;
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player != null) {
                try {
                    dispatchToPlayer(player, () -> hideAllOnPlayer(player, state, previous));
                } catch (RuntimeException | LinkageError refused) {
                    // State was detached before dispatch. The client also drops its bars on reconnect.
                }
            }
        }
    }

    private void render(Player player, PlayerBars state) {
        if (!renderingEnabled()) return;
        Set<Channel> ch = channels;
        if (ch.contains(Channel.BOSSBAR)) {
            syncBossbars(player, state);
        }
        renderAuxiliary(player, state, ch);
    }

    private void renderAuxiliary(Player player, PlayerBars state) {
        if (!renderingEnabled()) return;
        renderAuxiliary(player, state, channels);
    }

    private void renderAuxiliary(Player player, PlayerBars state, Set<Channel> ch) {
        if (ch.contains(Channel.ACTIONBAR)) {
            player.sendActionBar(joinTitles(state, actionbarSeparator));
        }
        if (ch.contains(Channel.TAB_FOOTER)) {
            player.sendPlayerListFooter(joinTitles(state, Component.newline()));
        }
    }

    private static Component joinTitles(PlayerBars state, Component separator) {
        Component out = Component.empty();
        boolean first = true;
        for (BarSnapshot snap : state.snapshots.values()) {
            if (!first) out = out.append(separator);
            out = out.append(snap.title());
            first = false;
        }
        return out;
    }

    private void hideBossbars(Player player, PlayerBars state) {
        clearHudRows(player, state.hudBars);
        for (BossBar bar : state.bars.values()) {
            player.hideBossBar(bar);
        }
        if (state.combinedBar != null) {
            player.hideBossBar(state.combinedBar);
            state.combinedVisible = false;
        }
        state.currentVisible = null;
    }

    private void syncBossbars(Player player, PlayerBars state) {
        if (state.bars.isEmpty()) {
            if (state.combinedBar != null && state.combinedVisible) {
                player.hideBossBar(state.combinedBar);
                state.combinedVisible = false;
            }
            state.currentVisible = null;
            return;
        }
        if (layoutMode == LayoutMode.COMBINED) {
            syncCombinedBossbar(player, state);
            return;
        }
        if (state.combinedVisible && state.combinedBar != null) {
            player.hideBossBar(state.combinedBar);
            state.combinedVisible = false;
        }
        if (layoutMode == LayoutMode.STACKED) {
            for (BossBar bar : state.bars.values()) {
                player.showBossBar(bar);
            }
            state.currentVisible = null;
            return;
        }
        // ROTATING: show exactly one — the current pick (or the first if none yet / invalidated).
        if (state.currentVisible == null || !state.bars.containsKey(state.currentVisible)) {
            state.currentVisible = state.bars.keySet().iterator().next();
            state.lastRotationTick = currentTick;
        }
        for (Map.Entry<NamespacedKey, BossBar> entry : state.bars.entrySet()) {
            if (entry.getKey().equals(state.currentVisible)) {
                player.showBossBar(entry.getValue());
            } else {
                player.hideBossBar(entry.getValue());
            }
        }
    }

    private void syncCombinedBossbar(Player player, PlayerBars state) {
        List<Map.Entry<NamespacedKey, BarSnapshot>> visible = state.snapshots.entrySet().stream()
                .filter(this::visibleInCombinedDisplay)
                .toList();
        if (visible.isEmpty()) {
            if (state.combinedBar != null && state.combinedVisible) {
                player.hideBossBar(state.combinedBar);
                state.combinedVisible = false;
            }
            for (BossBar bar : state.bars.values()) player.hideBossBar(bar);
            return;
        }
        Component title = combinedTitle(player, state);
        float progress = visible.stream()
                .map(entry -> entry.getValue().progress())
                .min(Float::compare)
                .orElse(1F);
        BossBar.Color color = BossBar.Color.PURPLE;
        BossBar.Overlay overlay = BossBar.Overlay.PROGRESS;
        if (state.combinedBar == null) {
            state.combinedBar = BossBar.bossBar(title, progress, color, overlay);
            state.combinedSnapshot = new BarSnapshot(title, progress, color, overlay);
        } else if (state.combinedSnapshot == null
                || !state.combinedSnapshot.matches(title, progress, color, overlay)) {
            state.combinedBar.name(title);
            state.combinedBar.progress(progress);
            state.combinedBar.color(color);
            state.combinedBar.overlay(overlay);
            state.combinedSnapshot = new BarSnapshot(title, progress, color, overlay);
        }
        if (!state.combinedVisible) {
            for (BossBar bar : state.bars.values()) {
                player.hideBossBar(bar);
            }
            player.showBossBar(state.combinedBar);
            state.combinedVisible = true;
        }
    }

    private Component combinedTitle(Player player, PlayerBars state) {
        Component title = Component.empty();
        boolean first = true;
        for (Map.Entry<NamespacedKey, BarSnapshot> entry : state.snapshots.entrySet()) {
            if (!visibleInCombinedDisplay(entry)) continue;
            if (!first) title = title.append(Component.text("   "));
            first = false;
            CustomBuff buff = CustomBuffRegistry.byId(entry.getKey().toString());
            Component icon = null;
            int remaining = 0;
            int level = 0;
            if (buff != null) {
                try {
                    BuffDisplaySettings display = displaySettings(buff);
                    icon = display.icon().isEmpty()
                            ? Component.empty()
                            : com.huidu.farmersdelight.api.text.FarmersDelightText.glyph(display.icon());
                    remaining = Math.max(0, buff.remainingSeconds(player));
                    level = Math.max(0, buff.level(player));
                    if (!display.showDuration()) remaining = 0;
                    if (!display.showAmplifier()) level = 0;
                } catch (RuntimeException | LinkageError ignored) {
                    // A failing addon must not prevent other registered buffs from rendering.
                    icon = null;
                }
            }
            if (icon == null || Component.empty().equals(icon)) {
                title = title.append(entry.getValue().title());
                continue;
            }
            title = title.append(icon);
            if (remaining > 0) {
                title = title.append(Component.text(" "
                        + com.huidu.farmersdelight.api.text.FarmersDelightText.formatDuration(remaining)));
            }
            if (level > 1) {
                title = title.append(Component.text(" ×" + level));
            }
        }
        return title;
    }

    private boolean visibleInCombinedDisplay(Map.Entry<NamespacedKey, BarSnapshot> entry) {
        CustomBuff buff = CustomBuffRegistry.byId(entry.getKey().toString());
        return buff == null || displaySettings(buff).visible();
    }

    private void tick() {
        currentTick++;
        if (!renderingEnabled()) {
            return;
        }
        if (players.isEmpty()) {
            // Self-cancel when the last tracked bar is gone; the locked recheck pairs with update()'s
            // computeIfAbsent + ensureTickTask so a fresh bar can never be stranded without a running pass.
            ensureTickTask();
            return;
        }
        Set<Channel> ch = channels;
        BuffHudRenderer generation = hudRenderer;
        boolean refreshCombined = usesCombinedDisplay() && currentTick % ICON_HUD_REFRESH_TICKS == 0;
        boolean rotate = backend == Backend.BOSSBAR && ch.contains(Channel.BOSSBAR)
                && layoutMode == LayoutMode.ROTATING;
        boolean refreshActionBar = ch.contains(Channel.ACTIONBAR)
                && currentTick % actionbarRefreshTicks == 0;
        if (!rotate && !refreshActionBar && !refreshCombined) {
            return;
        }
        for (Map.Entry<UUID, PlayerBars> entry : players.entrySet()) {
            PlayerBars state = entry.getValue();
            boolean canRotate;
            boolean canRefresh;
            boolean canRefreshCombined;
            synchronized (state) {
                canRotate = rotate && state.bars.size() > 1
                        && currentTick - state.lastRotationTick >= rotationIntervalTicks;
                canRefresh = refreshActionBar && !state.snapshots.isEmpty();
                canRefreshCombined = refreshCombined && (usesHud() || !state.snapshots.isEmpty());
            }
            if (!canRotate && !canRefresh && !canRefreshCombined) continue;
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player == null) continue;
            dispatchToPlayer(player, () -> {
                if (!started || !renderingEnabled() || generation != hudRenderer || !player.isOnline()
                        || players.get(entry.getKey()) != state) return;
                if (usesHud()) {
                    // A recent explicit refresh already sampled this player's effects.
                    if (state.hud.needsRefresh(currentTick, 2L)) refreshHud(player, state, generation);
                    return;
                }
                synchronized (state) {
                    if (rotate && state.bars.size() > 1
                            && currentTick - state.lastRotationTick >= rotationIntervalTicks) {
                        // Advance currentVisible to the next key in insertion order; wrap.
                        NamespacedKey next = findNext(state);
                        if (next != null) {
                            BossBar oldBar = state.currentVisible == null ? null : state.bars.get(state.currentVisible);
                            if (oldBar != null) player.hideBossBar(oldBar);
                            state.currentVisible = next;
                            state.lastRotationTick = currentTick;
                            player.showBossBar(state.bars.get(next));
                        }
                    }
                    // Re-send the action bar so it doesn't fade; it always shows all active buffs.
                    if (refreshActionBar && !state.snapshots.isEmpty()) {
                        player.sendActionBar(joinTitles(state, actionbarSeparator));
                    }
                    if (refreshCombined && !state.snapshots.isEmpty()) {
                        refreshRegisteredBuffsOnPlayer(player);
                    }
                }
            });
        }
    }

    private void dispatchToPlayer(Player player, Runnable task) {
        // A queued task can outlive its connection. Some CraftPlayer versions check only UUID in isOnline().
        Runnable action = () -> {
            if (Bukkit.getPlayer(player.getUniqueId()) == player) task.run();
        };
        if (plugin.scheduler().isFolia()) {
            if (Bukkit.isOwnedByCurrentRegion(player)) {
                action.run();
            } else {
                plugin.scheduler().runForEntity(player, action);
            }
            return;
        }
        // Paper: bossbar/actionbar/player-list updates belong on the main thread. Addons may call this from
        // their own threads (see the class javadoc), so hop there instead of running inline.
        if (Bukkit.isPrimaryThread()) {
            action.run();
        } else {
            plugin.scheduler().run(action);
        }
    }

    private static NamespacedKey findNext(PlayerBars state) {
        boolean returnNext = state.currentVisible == null;
        NamespacedKey first = null;
        for (NamespacedKey key : state.bars.keySet()) {
            if (first == null) first = key;
            if (returnNext) return key;
            if (key.equals(state.currentVisible)) returnNext = true;
        }
        // Wrapped past the end: return the first (i.e. wrap to start).
        return first;
    }

    private static float clamp(float progress) {
        if (Float.isNaN(progress) || progress < 0F) return 0F;
        if (progress > 1F) return 1F;
        return progress;
    }

    private static float quantize(float clamped) {
        return Math.round(clamped * PROGRESS_STEPS) / (float) PROGRESS_STEPS;
    }

    private static final class PlayerBars {
        final BuffHudTracker hud = new BuffHudTracker();
        final List<BossBar> hudBars = new ArrayList<>();
        // LinkedHashMap to preserve insertion order — rotation walks bars in the order addons created them,
        // which matches what a player would expect when reading the bossbar stack.
        final Map<NamespacedKey, BossBar> bars = new LinkedHashMap<>();
        // Snapshot of the last (title, progress, color, overlay) tuple actually pushed via the
        // BossBar setters. Lets update() return without touching Adventure when the incoming state
        // is identical — Adventure's setters compare on equals() too, but a Component.equals() walk
        // is not free and BAC's per-tick feeders re-build the same title every tick.
        final Map<NamespacedKey, BarSnapshot> snapshots = new LinkedHashMap<>();
        final Set<NamespacedKey> iconHudKeys = new java.util.HashSet<>();
        BossBar combinedBar;
        BarSnapshot combinedSnapshot;
        boolean combinedVisible;
        NamespacedKey currentVisible;
        long lastRotationTick;
    }

    private record BarSnapshot(Component title, float progress, BossBar.Color color, BossBar.Overlay overlay) {
        boolean matches(Component t, float p, BossBar.Color c, BossBar.Overlay o) {
            return Float.compare(progress, p) == 0
                    && color == c
                    && overlay == o
                    && Objects.equals(title, t);
        }
    }
}
