package com.huidu.farmersdelight;

import com.huidu.farmersdelight.advancement.AddonAdvancementRegistry;
import com.huidu.farmersdelight.advancement.AdvancementManager;
import com.huidu.farmersdelight.advancement.AdvancementSystem;
import com.huidu.farmersdelight.api.recipe.AddonRecipeFiles;
import com.huidu.farmersdelight.api.rule.CropRules;
import com.huidu.farmersdelight.api.rule.RecipeConditions;
import com.huidu.farmersdelight.api.rule.StationRules;
import com.huidu.farmersdelight.api.block.CuttingBoardInteractionHandler;
import com.huidu.farmersdelight.api.block.CuttingBoardInteractionMode;
import com.huidu.farmersdelight.api.enchant.FarmersDelightEnchantments;
import com.huidu.farmersdelight.api.event.FarmersDelightReloadEvent;
import com.huidu.farmersdelight.api.util.ShutdownBudget;
import com.huidu.farmersdelight.api.util.ShutdownGate;
import com.huidu.farmersdelight.block.behavior.BlockBehaviorConfigs;
import com.huidu.farmersdelight.block.behavior.CookingPotBlockBehavior;
import com.huidu.farmersdelight.block.behavior.CuttingBoardBlockBehavior;
import com.huidu.farmersdelight.block.behavior.MushroomColonyBehavior;
import com.huidu.farmersdelight.block.behavior.SkilletBlockBehavior;
import com.huidu.farmersdelight.block.behavior.StoveCookingBlockBehavior;
import com.huidu.farmersdelight.listener.BlockPlaceListener;
import com.huidu.farmersdelight.listener.FoodEatListener;
import com.huidu.farmersdelight.listener.HorseFeedTemptListener;
import com.huidu.farmersdelight.listener.RopeBlockListener;
import com.huidu.farmersdelight.listener.worlddata.AddonVillagerTradesPackLoader;
import com.huidu.farmersdelight.command.FarmersDelightCommandRegistrar;
import com.huidu.farmersdelight.command.ReloadPassTimings;
import com.huidu.farmersdelight.shutdown.BehaviorTeardown;
import com.huidu.farmersdelight.shutdown.ShutdownSteps;
import com.huidu.farmersdelight.shutdown.TeardownStep;
import com.huidu.farmersdelight.command.ReloadTiming;
import com.huidu.farmersdelight.config.ContainerReturnConfig;
import com.huidu.farmersdelight.config.ConfigLookup;
import com.huidu.farmersdelight.config.CookingPotExperienceRewardConfig;
import com.huidu.farmersdelight.config.CuttingBoardDisplayConfig;
import com.huidu.farmersdelight.config.EnchantmentSettings;
import com.huidu.farmersdelight.config.HeatSourceConfig;
import com.huidu.farmersdelight.config.PetFoodConfig;
import com.huidu.farmersdelight.config.StrawDropConfig;
import com.huidu.farmersdelight.config.StationSettings;
import com.huidu.farmersdelight.config.PluginConfigFiles;
import com.huidu.farmersdelight.config.DebugSettings;
import com.huidu.farmersdelight.config.KnifeSettings;
import com.huidu.farmersdelight.compat.AuraSkillsHook;
import com.huidu.farmersdelight.compat.LevelerExperienceRewards;
import com.huidu.farmersdelight.gui.CookingPotGui;
import com.huidu.farmersdelight.gui.GuiCacheInvalidator;
import com.huidu.farmersdelight.gui.GuiConfig;
import com.huidu.farmersdelight.gui.RecipeIngredientIcons;
import com.huidu.farmersdelight.gui.RecipeViewGui;
import com.huidu.farmersdelight.gui.recipebook.RecipeBookListener;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.loot.BurningDeathTracker;
import com.huidu.farmersdelight.loot.KnifeDropHandler;
import com.huidu.farmersdelight.manager.BuffBossbarManager;
import com.huidu.farmersdelight.manager.BuffSystem;
import com.huidu.farmersdelight.manager.CeDerivedReloadGate;
import com.huidu.farmersdelight.manager.DatapackCoordinator;
import com.huidu.farmersdelight.manager.HandleManager;
import com.huidu.farmersdelight.manager.SkilletManager;
import com.huidu.farmersdelight.manager.StoveManager;
import com.huidu.farmersdelight.manager.TickManager;
import com.huidu.farmersdelight.manager.TrayManager;
import com.huidu.farmersdelight.recipe.AdvancedTagGroups;
import com.huidu.farmersdelight.recipe.RecipeRegistrationDriver;
import com.huidu.farmersdelight.recipe.CookingPotRecipeManager;
import com.huidu.farmersdelight.recipe.RecipeDiscoveryManager;
import com.huidu.farmersdelight.recipe.CuttingBoardRecipeManager;
import com.huidu.farmersdelight.recipe.RecipeFileLoader;
import com.huidu.farmersdelight.recipe.SpecialRecipeLoader;
import com.huidu.farmersdelight.recipe.SpecialRecipeRegistry;
import com.huidu.farmersdelight.registry.BehaviorRegistrar;
import com.huidu.farmersdelight.startup.StartupVersionBanner;
import com.huidu.farmersdelight.util.CommonTagResolver;
import com.huidu.farmersdelight.util.InventoryViewerTracker;
import com.huidu.farmersdelight.util.CraftEngineTagBridge;
import com.huidu.farmersdelight.util.InteractionDebouncer;
import com.huidu.farmersdelight.util.ItemUtils;
import com.huidu.farmersdelight.util.compat.CustomItemPresence;
import com.huidu.farmersdelight.util.compat.KaleidoscopeCompat;
import com.huidu.farmersdelight.util.compat.ProtectionChecks;
import com.huidu.farmersdelight.util.scheduler.SchedulerAdapter;
import com.huidu.farmersdelight.visual.ProxyItemDisplayManager;
import com.huidu.farmersdelight.visual.ItemDisplayManager;
import com.huidu.farmersdelight.api.event.ProfessionCookingExperienceEvent;
import com.huidu.farmersdelight.api.visual.DisplayGroup;
import com.huidu.farmersdelight.pack.PackSection;
import com.huidu.farmersdelight.gui.editor.RecipeEditorListener;
import com.huidu.farmersdelight.gui.editor.RecipeEditorView;
import com.huidu.farmersdelight.pack.PackSections;
import com.huidu.farmersdelight.tool.ToolRegistry;
import com.huidu.farmersdelight.compat.PlaceholderApiHook;
import com.huidu.farmersdelight.config.ConfigBootstrap;
import com.huidu.farmersdelight.config.CuttingBoardSounds;
import net.momirealms.craftengine.bukkit.api.event.CraftEngineReloadEvent;
import net.momirealms.craftengine.bukkit.api.BukkitAdaptor;
import net.momirealms.craftengine.bukkit.plugin.BukkitCraftEngine;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.Location;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.enchantment.PrepareItemEnchantEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.plugin.java.JavaPlugin;
import org.bstats.bukkit.Metrics;

import java.io.IOException;
import java.io.File;
import java.util.ArrayList;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import com.huidu.farmersdelight.api.util.DatapackSupport;
import com.huidu.farmersdelight.datapack.FarmersDelightDatapacks;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import com.huidu.farmersdelight.config.DebugCategory;

public class FarmersDelightPlugin extends JavaPlugin implements Listener {

    private static volatile FarmersDelightPlugin instance;
    private static volatile boolean enabled = false;
    
    private CraftEngineReadinessCoordinator craftEngineReadinessCoordinator;
    private DatapackCoordinator datapackCoordinator;
    // CraftEngine hands pack sections over once per pack load; null when the section ids were taken by
    // another plugin or CraftEngine was not ready during onLoad. Read by the recipe and advancement loaders.
    private volatile PackSections packSections;

    private SchedulerAdapter scheduler;
    private TickManager tickManager;
    private TrayManager trayManager;
    private HandleManager handleManager;
    private StoveManager stoveManager;
    private SkilletManager skilletManager;
    private ItemDisplayManager itemDisplayManager;
    private KnifeDropHandler knifeDropHandler;
    private CookingPotRecipeManager cookingPotRecipeManager;
    private CuttingBoardRecipeManager cuttingBoardRecipeManager;
    private SpecialRecipeRegistry specialRecipeRegistry;
    // Owns every event listener and the reload/stop hooks their state needs; see ListenerRegistry.
    private final ListenerRegistry listeners = new ListenerRegistry(this);
    // Buff switch, bossbar manager and the online-player buff flush live in their own class.
    final BuffSystem buffSystem = new BuffSystem(this);
    // Owns the load-phase registrations that must complete before CraftEngine parses its packs.
    private final LoadPhaseRegistrar loadPhaseRegistrar = new LoadPhaseRegistrar(this);
    private final ConfigBootstrap configBootstrap = new ConfigBootstrap(this);
    final PluginConfigFiles configFiles = new PluginConfigFiles(this, configBootstrap);

    // Lazy-loaded, may be accessed concurrently by multiple region threads (awarding XP when collecting cooking pot results); uses volatile + double-checked locking,
    // consistent with RecipeEditorView.store.
    private volatile AuraSkillsHook auraSkillsHook;

    // volatile: reassigned on reload and read by region threads.
    volatile HeatSourceConfig heatSourceConfig;
    GuiConfig cookingPotGuiConfig;
    Map<String, GuiConfig> customCookingPotGuiConfigs = Map.of();
    YamlConfiguration guiConfig;
    volatile YamlConfiguration dropsConfig;
    volatile StrawDropConfig strawDropConfig;
    volatile PetFoodConfig petFoodConfig;
    volatile ContainerReturnConfig containerReturnConfig;
    volatile EnchantmentSettings enchantmentSettings = EnchantmentSettings.defaults();
    volatile boolean backstabEnchantmentEnabled;
    volatile CuttingBoardDisplayConfig cuttingBoardDisplayConfig;
    volatile CuttingBoardDisplayConfig skilletDisplayConfig;
    volatile CuttingBoardDisplayConfig stoveDisplayConfig;
    volatile CookingPotExperienceRewardConfig cookingPotExperienceRewardConfig;
    // Advancement runtime state (config switch, UAA manager, addon tabs) lives in its own class; this field only
    // carries it so the advancement lifecycle block does not grow inside the plugin class.
    final AdvancementSystem advancementSystem = new AdvancementSystem(this);
    private RecipeDiscoveryManager recipeDiscoveryManager;
    volatile StationSettings stationSettings;
    private final List<CuttingBoardInteractionHandler> cuttingBoardInteractionHandlers = new CopyOnWriteArrayList<>();
    volatile KnifeSettings knifeSettings = new KnifeSettings(Set.of(), Set.of());
    volatile DebugSettings debugSettings = new DebugSettings(false, Set.of());

    private final PrimaryWorldResolver primaryWorldResolver = new PrimaryWorldResolver(this);

    public static FarmersDelightPlugin getInstance() {
        return instance;
    }

    public static boolean isEnabled0() {
        return enabled;
    }

    /** The plugin jar on disk; JavaPlugin#getFile is protected, so collaborators need this accessor. */
    File pluginJarFile() {
        return getFile();
    }

    void loadRecipeManagers(String logKey) {
        RecipeFileLoader.resetReportedIssues();
        I18n.logDetail(DebugCategory.RECIPE, logKey);
        // Both loads read YAML from disk (the plugin's own files plus a scan of every CraftEngine pack's
        // farmersdelight/ directory) on the calling thread, which is a tick thread. Timed so the cost is
        // attributable: the warmup that follows reports its own number separately.
        long start = System.nanoTime();
        AddonRecipeFiles.reloadOwnedFiles();
        cookingPotRecipeManager.loadRecipes();
        long potNanos = System.nanoTime() - start;
        long boardStart = System.nanoTime();
        cuttingBoardRecipeManager.loadRecipes();
        long boardNanos = System.nanoTime() - boardStart;
        // Recipe set changed: drop the discovery obtain-trigger index so it rebuilds against the new recipes.
        if (recipeDiscoveryManager != null) {
            recipeDiscoveryManager.invalidateIndex();
        }
        I18n.logDetail(DebugCategory.RECIPE, "plugin.recipes_loaded_timing",
                "pot", potNanos / 1_000_000L,
                "board", boardNanos / 1_000_000L,
                "total", (potNanos + boardNanos) / 1_000_000L);
    }

    public boolean isAdvancementsEnabled() {
        return advancementSystem.isEnabled();
    }

    // Whether the advancement system may run, reporting the one cause worth a log line. Shared with the
    // readiness gate so both disable the system for the same reason instead of keeping their own checks.
    boolean advancementSystemUsable() {
        return advancementSystem.usable();
    }

    public boolean isBuffSystemEnabled() {
        return buffSystem.isEnabled();
    }

    void disableAdvancementSystem() {
        listeners.unregisterAchievementListener();
        advancementSystem.disable();
        queueAdvancementDatapackRemoval(I18n.formatConsole("plugin.datapack_reason_remove_disabled_advancements"));
    }

    public void reportContentSummaryWhenReady() {
        if (craftEngineReadinessCoordinator != null) {
            craftEngineReadinessCoordinator.reportContentSummaryWhenReady();
        }
    }

    public void requestContentSummary() {
        if (craftEngineReadinessCoordinator != null) {
            craftEngineReadinessCoordinator.requestContentSummary();
        }
    }

    void refreshAdvancementSystem(boolean reloading) {
        if (!advancementSystem.usable()) {
            disableAdvancementSystem();
            return;
        }

        if (!advancementSystem.prepare(reloading)) {
            return;
        }

        listeners.registerAchievementListener();

        // Remove any legacy advancement datapacks to avoid their vanilla advancement tree duplicating the UAA tab.
        queueAdvancementDatapackRemoval(I18n.formatConsole("plugin.datapack_reason_remove_legacy_advancements"));

        // FD's own tab is up: (re)build any addon-registered tabs now that UAA + CraftEngine items are ready.
        advancementSystem.refreshAddonTabs(reloading);

        // A rebuild (/ce reload) recreates the UAA tab, which drops it from online clients. Re-show FD's own
        // tab to online players (no-op on first load — no one is online yet). Addon tabs re-sync in onSystemReady.
        advancementSystem.resyncOnline();

        // On a rebuild the first resync packet can land while the client is still re-applying CraftEngine's
        // resource pack, so it is dropped and the tab only returns after the player re-fetches. Force a full
        // re-send a short while later so the settled client receives the tree.
        if (reloading) {
            advancementSystem.resyncLater();
        }
    }

    @Override
    public void onLoad() {
        instance = this;
        I18n.init(this);
        configBootstrap.ensureConfigDefaults();
        // ensureConfigDefaults has just guaranteed config.yml exists, so the debug switch is readable this
        // early and the load-phase detail lines below can be surfaced by their category like the rest.
        loadDebugFlags();
        packSections = loadPhaseRegistrar.register();
    }

    private static final String RELOAD_GUARD_PROPERTY = "farmersdelight.enabled.in.this.jvm";
    private boolean enabledSuccessfully = false;

    // FarmersDelight's bStats plugin id.
    private static final int BSTATS_PLUGIN_ID = 32571;
    // Held so the disable sequence can stop bStats' own reporting task.
    private Metrics metrics;
    // Held so a runtime disable can unregister the PlaceholderAPI expansion.
    private PlaceholderApiHook placeholderApiHook;

    // Required host platform; excluded from enchantment-conflict detection (it hooks the enchant event to manage
    // its own custom items and is always present, so it is not a competing enchantment system).
    private static final String HOST_PLUGIN_NAME = "CraftEngine";

    @Override
    public void onEnable() {
        if (System.getProperty(RELOAD_GUARD_PROPERTY) != null) {
            I18n.logSevere("plugin.no_hot_reload", "name", "FarmersDelight");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        System.setProperty(RELOAD_GUARD_PROPERTY, "1");

        enabled = true;

        if (BuildFlags.DEBUG_TOOLS) {
            I18n.logWarning("plugin.debug_tools_build");
        }

        prepareRuntime();
        wireContent();
        wireInteraction();
        finishStartup();
    }

    /** Config, language and the two CraftEngine-facing coordinators, before anything reads content. */
    private void prepareRuntime() {
        // onLoad already ensured the files exist; re-running the install pass here would only repeat its
        // per-file existence and readability checks before migrateConfigKeys() merges the same files.
        configBootstrap.migrateConfigKeys();
        // Startup detail logging reads these flags during I18n initialization and Folia detection.
        loadDebugFlags();
        I18n.init(this);
        configBootstrap.validateConfigTypes();

        scheduler = new SchedulerAdapter(this);
        craftEngineReadinessCoordinator = new CraftEngineReadinessCoordinator(this);
        datapackCoordinator = new DatapackCoordinator(this);
        if (scheduler.isFolia()) {
            // Reported as a field of the startup config summary rather than its own line.
            I18n.logDetail(DebugCategory.STARTUP, "plugin.folia_scheduler");
        }

        // Build the protection facade over all installed land plugins; WorldGuard flags were already
        // registered in onLoad. Non-WG land plugins gate through CraftEngine's AntiGriefLib provider.
        ProtectionChecks.init(this);

        loadConfigs();
        ToolRegistry.refresh();
        logStartupSummary();
    }

    /** Recipe managers and discovery, which run against CraftEngine content as soon as it exists. */
    private void wireContent() {
        knifeDropHandler = new KnifeDropHandler(this);
        getServer().getPluginManager().registerEvents(knifeDropHandler, this);

        cookingPotRecipeManager = new CookingPotRecipeManager(this);

        cuttingBoardRecipeManager = new CuttingBoardRecipeManager(this);

        if (craftEngineReadinessCoordinator.isReady()) {
            craftEngineReadinessCoordinator.loadRecipesWhenReady("plugin.loading_recipes");
        }

        // The watchdog and recipe-discovery listeners are registered once, in the ListenerRegistry order
        // that ListenerRegistrationOrderTest pins. They were previously also registered here, which made
        // every CE-reload recipe restore and every join/quit/pickup discovery pass run twice.
        recipeDiscoveryManager = new RecipeDiscoveryManager(this);
        recipeDiscoveryManager.load();

        specialRecipeRegistry = new SpecialRecipeRegistry();
        SpecialRecipeLoader.load(this, specialRecipeRegistry);
        // Periodic flush so unlocks survive a crash (no-op while unchanged, ~5 min). File write runs async,
        // off the Folia global region thread.
        scheduler().runRepeating(() -> {
            RecipeDiscoveryManager manager = recipeDiscoveryManager;
            // Skip the async hop entirely while the feature is off: there is nothing to flush, and the
            // flag can be turned on by a reload, so the task stays registered rather than being cancelled.
            if (manager != null && manager.isEnabled()) {
                // A refused task is not a lost flush: the state stays dirty and the next round retries.
                scheduler().tryRunAsync(() -> {
                    RecipeDiscoveryManager current = recipeDiscoveryManager;
                    if (current != null && current.isEnabled()) {
                        current.save();
                    }
                });
            }
        }, 6000L, 6000L);
    }

    /** Listeners, tick manager and the block managers that own per-chunk state. */
    private void wireInteraction() {
        listeners.registerInteractionHandlers();

        tickManager = new TickManager(this);
        tickManager.start();

        itemDisplayManager = new ProxyItemDisplayManager(this);
        if (itemDisplayManager.isAvailable()) {
            I18n.logDetail(DebugCategory.STARTUP, "plugin.proxy_display_enabled");
        } else {
            I18n.logWarning("plugin.proxy_display_unavailable");
        }

        stoveManager = new StoveManager(this);
        skilletManager = new SkilletManager(this);
        trayManager = new TrayManager(this);
        handleManager = new HandleManager(this);
        buffSystem.start(listeners::registerVisualAndWorldHandlers);

        listeners.registerDamageTypeDatapack();
    }

    /** Readiness hand-off, commands, optional bridges and the metrics task. */
    private void finishStartup() {
        // Every call below reads CraftEngine content, which is normally still loading while FarmersDelight
        // enables (FD is declared to load before CraftEngine finishes its packs). The coordinator runs them
        // now when CraftEngine is already up, and otherwise retries until its content exists — so the
        // warm-up does not depend on CraftEngine's reload event arriving.
        craftEngineReadinessCoordinator.startupReadinessWork();

        registerMainCommand();

        // Cross-thread-safe viewer state for the basket/container transfer guards (CE's own viewer list is not
        // thread-safe on Folia).
        getServer().getPluginManager().registerEvents(new InventoryViewerTracker(), this);
        getServer().getPluginManager().registerEvents(new BurningDeathTracker(this), this);

        // PlaceholderAPI bridge — registers iff PAPI is loaded so HUD plugins (BetterHud, MythicHud,
        // etc.) can read every CustomBuffRegistry entry per player. Soft-dep, no-op when absent.
        if (getServer().getPluginManager().getPlugin("PlaceholderAPI") != null) {
            try {
                PlaceholderApiHook hook = new PlaceholderApiHook(this);
                hook.register();
                placeholderApiHook = hook;
                I18n.logDetail(DebugCategory.STARTUP, "plugin.papi_bridge_registered");
            } catch (Throwable t) {
                I18n.logWarning("plugin.papi_bridge_failed", "error", t.getMessage());
            }
        }

        // bStats metrics: anonymous server/plugin stats. Opt out globally via plugins/bStats/config.yml.
        // bStats is bundled and relocated by shadowJar, so its own relocation self-check passes and the
        // copy stays private to this plugin instead of racing other plugins' copies for the shared name.
        if (BSTATS_PLUGIN_ID > 0) {
            try {
                metrics = new Metrics(this, BSTATS_PLUGIN_ID);
            } catch (Throwable t) {
                I18n.logWarning("plugin.bstats_failed", "error", t.getMessage());
            }
        }

        // The server already prints "Enabling FarmersDelight vX" ; the startup config and content
        // summary lines carry everything a second "enabled" line would not.
        I18n.logDetail(DebugCategory.STARTUP, "plugin.enabled");
        enabledSuccessfully = true;
    }

    @Override
    public void onDisable() {
        enabled = false;
        // The other plugin's runtime registries outlive this plugin: drop the tag source and the knives this
        // plugin contributed before its listeners and tasks are torn down.
        KaleidoscopeCompat.shutdown();
        boolean folia = scheduler != null && scheduler.isFolia();

        // Rules are addon-owned static state. FD shutdown must not leave them pointing at a disabled
        // plugin; addons re-register from onEnable after a restart, and a later unregister is a no-op.
        StationRules.clearAll();
        CropRules.clearAll();
        RecipeConditions.clearAll();

        // Runtime disable warning: CraftEngine and per-chunk block-entity state keep references to FD listeners,
        // scheduler tasks and block behaviors, so a closed classloader throws NoClassDefFoundError on late calls.
        // The plugin cannot unwind CE's registrations; clean up best-effort below and tell the admin to restart.
        if (enabledSuccessfully && !getServer().isStopping()) {
            I18n.logSevere("plugin.stale_classloader", "name", "FarmersDelight");
        }

        // MUST be first: stop event delivery before tearing down listener state. Vanilla code keeps firing during
        // onDisable and a draining plugin classloader throws on late-bound lambda calls, so pulling listeners off
        // first makes the rest of the shutdown order independent of event timing.
        // One deadline for every best-effort persistence step below: per-step timeouts would add their SUM, so the
        // tail shares a budget and a spent budget skips the rest. Structural teardown (listeners, tasks, caches) is
        // in-memory and not budgeted; budgeted steps report through the same language keys as runDisableStep.
        shutdownSteps.beginBudget(ShutdownBudget.ofMillis(
                        getConfigInt(DEFAULT_SHUTDOWN_WAIT_MILLIS, "performance.shutdown-wait-millis"), getLogger())
                .withMessages(
                        I18n.formatConsole("plugin.disable_step_failed"),
                        I18n.formatConsole("plugin.disable_budget_exhausted")));

        // Order inside ListenerRegistry#stop: event delivery is detached before any listener state is torn
        // down, then the listeners' own tasks stop, then the world/chunk handlers detach.
        runDisableStep("plugin.disable_step_unregister_listeners", listeners::stop);
        runDisableStep("plugin.disable_step_clear_viewer_tracker", InventoryViewerTracker::clear);
        runDisableStep("plugin.disable_step_clear_burning_tracker", BurningDeathTracker::clear);

        // bStats keeps a task of its own; its reports are useless once the plugin is going away, and
        // shutting it down here is what stops it from holding a reference to a disabled plugin instance.
        runDisableStep("plugin.disable_step_shutdown_metrics", () -> {
            Metrics current = metrics;
            metrics = null;
            if (current != null) {
                current.shutdown();
            }
        });

        runDisableStep("plugin.disable_step_unregister_placeholderapi", () -> {
            PlaceholderApiHook hook = placeholderApiHook;
            placeholderApiHook = null;
            if (hook != null) {
                hook.unregisterExpansion();
            }
        });

        runDisableStep("plugin.disable_step_stop_tick_manager", () -> {
            if (tickManager != null) {
                tickManager.stop();
                tickManager = null;
            }
        });

        // Stop the block managers' own tick tasks before the budgeted saves below: they read the tick manager
        // that was just cleared (NPE would kill the repeating task) and they must not keep cooking, dropping
        // items or advancing display state after the data they own has been written to disk.
        runDisableStep("plugin.disable_step_suspend_block_tick_tasks", () -> {
            if (stoveManager != null) {
                stoveManager.suspendTickTask();
            }
            if (skilletManager != null) {
                skilletManager.suspendTickTasks();
            }
        });

        runBudgetedDisableStep("plugin.disable_step_save_recipe_discovery", () -> {
            if (recipeDiscoveryManager != null) {
                recipeDiscoveryManager.save();
            }
        });

        runBudgetedDisableStep("plugin.disable_step_save_player_buffs", () -> {
            // A runtime disable (plugin manager, CE watchdog cascade) fires no quit events, so the
            // quit-time buff save never runs; persist every online player's buff state before the
            // effect listener stop below wipes the live maps and unregisters the buffs. On a normal
            // stop players were already kicked (and saved on quit), making this a no-op re-write.
            buffSystem.saveOnlinePlayerBuffs(disableBudget());
        });

        runDisableStep("plugin.disable_step_close_cooking_pot_guis", CookingPotGui::cleanupAll);
        runDisableStep("plugin.disable_step_close_recipe_view_guis", () -> {
            RecipeViewGui.cleanupAll();
            RecipeEditorListener.reset();
            // Same for RecipeBookListener: reset its flag, otherwise after a soft restart click/drag events
            // are no longer cancelled and items can be duped.
            RecipeBookListener.reset();
        });
        runBudgetedDisableStep("plugin.disable_step_save_block_data", this::saveAllBlockData);

        runDisableStep("plugin.disable_step_clear_placement_cache", this::cleanupPlacementCache);
        runDisableStep("plugin.disable_step_clear_interaction_debounce_cache", this::cleanupInteractionDebouncer);

        runDisableStep("plugin.disable_step_cleanup_stoves", () -> {
            if (stoveManager != null) {
                stoveManager.cleanup();
                stoveManager = null;
            }
        });

        runDisableStep("plugin.disable_step_cleanup_skillets", () -> {
            if (skilletManager != null) {
                skilletManager.cleanup();
                skilletManager = null;
            }
        });

        runDisableStep("plugin.disable_step_cleanup_bossbars", buffSystem::stop);

        runDisableStep("plugin.disable_step_cleanup_item_displays", () -> {
            if (itemDisplayManager != null) {
                itemDisplayManager.cleanup();
                itemDisplayManager = null;
            }
        });

        // One ordered plan instead of a block per behavior: the order is load-bearing and pinned by test.
        for (TeardownStep step : BehaviorTeardown.steps(!folia)) {
            runDisableStep(step.id(), step);
        }
        runDisableStep("plugin.disable_step_clear_behavior_config_lists", BlockBehaviorConfigs::clear);

        runDisableStep("plugin.disable_step_cancel_pending_tasks", () -> {
            if (craftEngineReadinessCoordinator != null) {
                craftEngineReadinessCoordinator.cancelPendingTasks();
                craftEngineReadinessCoordinator = null;
            }
            if (datapackCoordinator != null) {
                datapackCoordinator.cancelPendingTasks();
                datapackCoordinator = null;
            }
        });

        runDisableStep("plugin.disable_step_shutdown_scheduler", () -> {
            if (scheduler != null) {
                // Drains within whatever is left of the shared budget instead of its own fixed wait.
                scheduler.shutdown(disableBudget());
                scheduler = null;
            }
        });

        // The pool drained above, so an editor save still counted here is one that budget could not finish:
        // report it rather than let it disappear with the plugin.
        int pendingEditorWrites = RecipeEditorView.pendingEditorWrites();
        if (pendingEditorWrites > 0) {
            getLogger().warning(I18n.formatConsole("plugin.recipe_saves_pending",
                    "count", String.valueOf(pendingEditorWrites)));
        }

        knifeDropHandler = null;
        cookingPotRecipeManager = null;
        cuttingBoardRecipeManager = null;
        auraSkillsHook = null;

        heatSourceConfig = null;
        cookingPotGuiConfig = null;
        cookingPotExperienceRewardConfig = null;
        dropsConfig = null;
        strawDropConfig = null;

        if (advancementSystem.manager() != null) {
            advancementSystem.dispose();
        }

        I18n.logInfo("plugin.disabled");
        I18n.cleanup();
        // Do not leave the disabled plugin instance reachable through the public API singleton.
        instance = null;
    }

    // paper-plugin.yml has no "commands:" section, so the command is registered through Paper's
    // lifecycle API instead of getCommand(). BasicCommand maps 1:1 onto the existing
    // CommandExecutor/TabCompleter, so the handler itself is unchanged.
    private void registerMainCommand() {
        FarmersDelightCommandRegistrar.register(this);
    }

    void runDisableStep(String stepKey, Runnable action, Object... stepArgs) {
        shutdownSteps.run(stepKey, action, stepArgs);
    }

    void runBudgetedDisableStep(String stepKey, Runnable action) {
        shutdownSteps.runBudgeted(stepKey, action);
    }

    private static final int DEFAULT_SHUTDOWN_WAIT_MILLIS = 5000;
    private final ShutdownSteps shutdownSteps = new ShutdownSteps(getLogger());

    /** The shared deadline of the running disable, for the teardown steps that measure themselves against it. */
    private ShutdownBudget disableBudget() {
        return shutdownSteps.budget();
    }

    private void cleanupPlacementCache() {
        BlockPlaceListener.cleanup();
    }

    private void cleanupInteractionDebouncer() {
        InteractionDebouncer.cleanup();
    }

    /**
     * Persists the state that needs a live scheduler while the plugin is still enabled.
     */
    public void flushBeforeRuntimeDisable() {
        buffSystem.flushBeforeRuntimeDisable(disableBudget());
    }

    // Every station manager owns its own state, so each flush is isolated: a manager that cannot write (a
    // missing class, a broken CraftEngine handle) must not skip the managers after it, and the shutdown path
    // has no retry. Each failure is logged with its own step name; the sequence itself never throws.
    private void saveAllBlockData() {
        WorldDataPersistence.saveAllBlockData(this);
    }

    // ignoreCancelled: WorldUnloadEvent is cancellable, and this handler passivates + drops skillet/stove
    // entries — running it for an already-cancelled unload would needlessly strip a live world's visuals.
    // A cancellation AFTER this priority still self-heals: the entry-creation flush hooks re-hydrate each
    // block from its controller snapshot on the first interaction.
    @EventHandler(ignoreCancelled = true)
    public void onWorldUnload(WorldUnloadEvent event) {
        saveWorldBlockData(event.getWorld());

        UUID worldId = event.getWorld().getUID();
        CookingPotBlockBehavior.cleanupWorld(worldId);
        CuttingBoardBlockBehavior.cleanupWorld(worldId);
        SkilletBlockBehavior.cleanupWorld(worldId);
        StoveCookingBlockBehavior.cleanupWorld(worldId);
        if (tickManager != null) {
            tickManager.cleanupWorld(worldId);
        }

        if (itemDisplayManager != null) {
            // Remove all proxy display entities for the unloaded world, so stale entries don't linger in the displays map
            // until a chunk unload event that may never fire.
            itemDisplayManager.cleanupWorld(worldId);
        }
    }

    private void saveWorldBlockData(World world) {
        WorldDataPersistence.saveWorldBlockData(this, world);
    }

    public void queueDatapackReload(String reason) {
        if (datapackCoordinator != null) {
            datapackCoordinator.queueReload(reason);
        }
    }

    private void queueAdvancementDatapackRemoval(String reason) {
        if (datapackCoordinator != null) {
            datapackCoordinator.queueRemoval(reason);
        }
    }

    @EventHandler
    public void onCraftEngineReload(CraftEngineReloadEvent event) {
        // CraftEngine also fires this while it disables. At that point its item registry is already empty, so a
        // queued recipe pass would report every result item and tag ingredient as invalid and then have nothing
        // to publish. The server is going down (or this plugin already is), so there is no reload work to do.
        if (ShutdownGate.isClosing(this)) {
            return;
        }
        // A CraftEngine reload is the only event that makes the CE-derived reload work stale.
        ceDerivedReloadGate.bumpRevision();
        // The reload can also have removed every custom item, so the remembered "custom items exist" answer
        // has to be re-asked; a reload that loads items needs no reset because only positives are remembered.
        CustomItemPresence.invalidate();
        // A transient AntiGriefLib resolution failure before/during the reload must not disable land checks
        // for the rest of the server run.
        ProtectionChecks.reset();
        if (craftEngineReadinessCoordinator != null) {
            craftEngineReadinessCoordinator.queueReloadProcessing();
        }
    }

    public void reloadRecipesWhenReady(String reason) {
        if (craftEngineReadinessCoordinator != null) {
            craftEngineReadinessCoordinator.loadRecipesWhenReady(reason);
        }
    }

    /**
     * The one recipe registration driver. Every sharded caller reaches it from here, so each state owner gets
     * one round, one armed task drains them all, and disabling the plugin cancels every round. A round
     * publishes only from its own tail, as a complete immutable snapshot.
     */
    public RecipeRegistrationDriver recipeRegistrations() {
        RecipeRegistrationDriver current = recipeRegistrations;
        if (current == null) {
            synchronized (reloadTimingLock) {
                if (recipeRegistrations == null) {
                    recipeRegistrations = new RecipeRegistrationDriver(
                            tick -> scheduler().runRepeating(tick, 1, 1));
                }
                current = recipeRegistrations;
            }
        }
        return current;
    }

    /** Entries a reload rebuilds per tick; 0 is treated as 1 so a bad value cannot stall the pass. */
    public int recipeRegistrationBudget() {
        return Math.max(1, getConfig().getInt("performance.budgets.reload-recipe-registrations-per-tick", 32));
    }

    /** Plugin disable: the running pass is dropped, so no half-registered batch survives the shutdown. */
    public void cancelRecipeRegistrations() {
        RecipeRegistrationDriver current = recipeRegistrations;
        if (current != null) {
            current.cancel();
        }
    }

    void refreshAfterCraftEngineReload() {
        // Re-apply the registrations other plugins made through ContentRegistration before anything below
        // reads the fresh pack content. CraftEngine keeps its built-in type registries for the whole
        // class-loader lifetime, so this is defence in depth; it is idempotent either way, because ids
        // CraftEngine already reports are skipped.
        BehaviorRegistrar.replayContentRegistrations(this);
        ReloadCacheInvalidator.clear();
        AddonVillagerTradesPackLoader.reload(this);
        if (specialRecipeRegistry != null) {
            specialRecipeRegistry.invalidateIndex();
            // Re-apply the special-recipe sources: a CraftEngine pack reload may have changed the cards it
            // declares, and this is the only pass that sees the fresh pack sections.
            SpecialRecipeLoader.load(this, specialRecipeRegistry);
        }

        // The next three are derived from CraftEngine's registries, not from the plugin's files: the pet-food
        // setting, the stove and the skillet caches all read what CraftEngine registered or the server's
        // campfire recipes.
        if (ceDerivedReloadGate.needsRefresh()) {
            // Pet food is declared as a CraftEngine item setting, so the scan in loadConfigs() only sees
            // anything once CraftEngine has registered its items; it is repeated on the first pass that can see
            // them. PetFoodListener reads the config per interaction, so only the tempt list needs refreshing.
            petFoodConfig = configFiles.loadPetFood(getConfig().getConfigurationSection("pet-foods"));
            if (listeners.horseFeedTemptListener() != null) {
                listeners.horseFeedTemptListener().reload();
            }

            if (stoveManager != null) {
                stoveManager.reloadRecipeCache();
            }
            if (skilletManager != null) {
                skilletManager.reloadRecipeCache();
            }
            ceDerivedReloadGate.markApplied();
        }
    }

    private void reloadCommon(boolean reloadLanguages) {
        // Registration is idempotent and skips ids CraftEngine already reports, so re-applying it here keeps
        // another plugin's registrations alive across /fd reload without re-registering the plugin's own content.
        BehaviorRegistrar.replayContentRegistrations(this);
        long reloadStart = System.nanoTime();
        // One parse per user file for this whole pass: validation and the load pass read the same four files,
        // and a reload could not see two different contents anyway. Closed in the finally below, so a later
        // `/fd reload gui` (which opens no pass of its own) reads the current file rather than this pass's parse.
        configBootstrap.beginReload();
        try {
            reloadCommonBody(reloadLanguages, reloadStart);
        } finally {
            configBootstrap.endReload();
        }
    }

    private void reloadCommonBody(boolean reloadLanguages, long reloadStart) {
        reloadPassTimings.reset();
        long phase = System.nanoTime();
        configBootstrap.ensureConfigDefaults();
        reloadConfig();
        long readConfigNanos = System.nanoTime() - phase;
        phase = System.nanoTime();
        configBootstrap.migrateConfigKeys();
        long migrateNanos = System.nanoTime() - phase;
        phase = System.nanoTime();
        configBootstrap.prefetchReloadFiles();
        configBootstrap.validateConfigTypes();
        long validateNanos = System.nanoTime() - phase;
        boolean previousAdvancementsEnabled = advancementSystem.isEnabled();
        phase = System.nanoTime();
        loadConfigs();
        long loadNanos = System.nanoTime() - phase;
        long configNanos = readConfigNanos + migrateNanos + validateNanos + loadNanos;
        phase = System.nanoTime();
        ToolRegistry.refresh();
        listeners.refreshEnchantmentFallback();
        if (reloadLanguages) {
            I18n.reload();
        }
        long toolsNanos = System.nanoTime() - phase;
        phase = System.nanoTime();
        ReloadCacheInvalidator.clear();
        MushroomColonyBehavior.reloadMushroomSupportCache(this);
        long cachesNanos = System.nanoTime() - phase;
        phase = System.nanoTime();

        // drops.yml carries only the straw registry now. This phase is the one that reruns every
        // CraftEngine-backed cache (campfire recipe scans, display entities), so it is timed separately: it is
        // the part that scales with how much CE content the server has.
        if (stoveManager != null) {
            stoveManager.reloadConfig();
            stoveManager.reloadRecipeCache();
        }
        if (tickManager != null) {
            tickManager.reloadConfig();
        }
        if (itemDisplayManager instanceof ProxyItemDisplayManager proxyItemDisplayManager) {
            proxyItemDisplayManager.reload();
        }
        CuttingBoardBlockBehavior.refreshDisplayEntities();
        if (skilletManager != null) {
            skilletManager.reloadConfig();
            skilletManager.reloadRecipeCache();
        }
        long managersNanos = System.nanoTime() - phase;
        phase = System.nanoTime();
        listeners.reload(buffSystem.isEnabled());
        if (recipeDiscoveryManager != null) {
            recipeDiscoveryManager.reloadConfig();
        }
        if (previousAdvancementsEnabled != advancementSystem.isEnabled()) {
            refreshAdvancementSystem(true);
        }
        long listenersNanos = System.nanoTime() - phase;

        reloadPassTimings.recordPhases(configNanos, toolsNanos, managersNanos, listenersNanos);
        // The addon pass is a separate tick and has not run yet; it overwrites this when it lands.
        reloadPassTimings.recordAddons(0L);

        // A full reload runs synchronously inside one tick, so on a large server it is the single biggest
        // server-thread stall the plugin causes. The split says which phase to attack; it is off unless the
        // `reload` debug category is on, so a normal server never pays for the timing itself.
        I18n.logDetail(DebugCategory.RELOAD, "plugin.reload_breakdown",
                "total", (System.nanoTime() - reloadStart) / 1_000_000L,
                "config", configNanos / 1_000_000L,
                "tools", toolsNanos / 1_000_000L,
                "caches", cachesNanos / 1_000_000L,
                "managers", managersNanos / 1_000_000L,
                "listeners", listenersNanos / 1_000_000L);
        // The config bucket on its own does not say whether the cost is disk, merging or validation, and each
        // of those points at a different fix (read off-thread / merge fewer keys / validate fewer files).
        I18n.logDetail(DebugCategory.RELOAD, "plugin.reload_breakdown_config",
                "read", readConfigNanos / 1_000_000L,
                "migrate", migrateNanos / 1_000_000L,
                "validate", validateNanos / 1_000_000L,
                "load", loadNanos / 1_000_000L);
    }

    public void reloadAll() {
        reloadCommon(true);
        reloadRecipesWhenReady("plugin.reloading_recipes");
        // The per-type recipe line is on the recipe detail channel, so the reloaded counts would otherwise
        // never reach the operator who just edited a recipe file. The summary dedupes on its counts digest,
        // so a reload that changed nothing stays silent.
        reportContentSummaryWhenReady();

        // Addons rebuild their own content off this event, synchronously. It runs on the next tick so their work
        // does not stack onto this command's tick; see notifyAddonsOfReload for why that is safe.
        notifyAddonsOfReload("reloadAll");
        logReloadEvent("plugin.configuration_reloaded");
    }

    public void reloadMainConfigOnly() {
        reloadCommon(false);
        logReloadEvent("plugin.main_configuration_reloaded");
    }

    public void reloadGuiConfig() {
        configBootstrap.ensureConfigDefaults();
        guiConfig = configFiles.loadGui();
        ConfigurationSection cookingPotSection = guiConfig.getConfigurationSection("cooking-pot-gui");
        cookingPotGuiConfig = cookingPotSection != null
                ? GuiConfig.fromConfig(cookingPotSection)
                : GuiConfig.createDefault();
        customCookingPotGuiConfigs = loadCustomCookingPotGuiConfigs(guiConfig);
        RecipeEditorView.reloadGui(guiConfig);
        GuiCacheInvalidator.clearConfigCachesAndCloseOpenGuis();
        logReloadEvent("plugin.gui_configuration_reloaded", "file", "gui.yml");
    }

    public void reloadLanguageFiles() {
        I18n.reload();
        // GUI item names/lore come from language files and are cached, so invalidate those caches
        // and close open GUIs to force a rebuild in the new language.
        GuiCacheInvalidator.clearConfigCachesAndCloseOpenGuis();
        logReloadEvent("plugin.language_files_reloaded");
    }

    private void fireReloadEvent(String reason) {
        try {
            Bukkit.getPluginManager().callEvent(new FarmersDelightReloadEvent(reason));
        } catch (RuntimeException | LinkageError failure) {
            // Addons are independent plugins; one broken reload listener must not abort FD's own reload pass.
            // (Bukkit may already have delivered the event to earlier listeners; this only preserves FD's tail.)
            getLogger().log(java.util.logging.Level.WARNING,
                    "FarmersDelight addon reload listener failed for reason '" + reason + "'", failure);
        }
    }

    /**
     * Notifies addons that content changed, on the next tick rather than inside the command tick.
     */
    public void notifyAddonsOfReload(String reason) {
        if (scheduler == null) {
            fireReloadEvent(reason);
            return;
        }
        // CE clears registries asynchronously; a cached positive item probe is not a readiness signal.
        scheduler.runLater(() -> craftEngineReadinessCoordinator.runWhenReady(() -> {
            long addonStart = System.nanoTime();
            fireReloadEvent(reason);
            long addonNanos = System.nanoTime() - addonStart;
            reloadPassTimings.recordAddons(addonNanos);
            // Timed separately because this work is invisible in the reloadCommon breakdown: on a server with
            // several addons it can exceed everything FarmersDelight does itself.
            I18n.logDetail(DebugCategory.RELOAD, "plugin.reload_addons", "ms", addonNanos / 1_000_000L);
            // Now that the addon pass has landed, repeat the summary in the console with the complete split.
            I18n.logDetail(DebugCategory.RELOAD, "plugin.reload_report",
                    "total", reloadTotalMillis(),
                    "split", reloadTimingSummary());
        }), 1L);
    }

    /**
     * Minimum spacing between two accepted /fd reload runs, in milliseconds; 0 disables the spacing but
     * still refuses a reload while one is running.
     */
    public long reloadCooldownMillis() {
        return Math.max(0, getConfigInt(2, "reload.cooldown-seconds")) * 1000L;
    }

    /** Phase timings of the last reload, so the command can report them the way CraftEngine does. */
    private final PluginConfigAssembly configAssembly = new PluginConfigAssembly(this);

    private final Object reloadTimingLock = new Object();
    private volatile RecipeRegistrationDriver recipeRegistrations;

    /** Guards the steps derived from CraftEngine's registries (pet food, stove/skillet recipe caches). */
    private final CeDerivedReloadGate ceDerivedReloadGate = new CeDerivedReloadGate();

    private final ReloadPassTimings reloadPassTimings = new ReloadPassTimings();

    /** Reports reload time and phase costs; addon costs may arrive on the following tick. */
    public String reloadTimingSummary() {
        return ReloadTiming.composeSegments(reloadTotalMillis(), reloadPhaseNanos());
    }

    /**
     * Starts a reload pass: the phase figures of the previous pass are dropped, so nothing can be reported
     * next to a total it does not belong to.
     */
    public void beginReloadPass() {
        // The command answers its own sender with the styled receipt, so the console lines this pass would
        // otherwise print are the same event a second time; anything else has no other visible line.
        synchronized (reloadTimingLock) {
            ReloadTiming.resetTargeted();
            reloadPassTimings.begin(true);
        }
    }

    /** The pass is over: the next one is not command-driven until a command starts it again. */
    public void endReloadPass() {
        reloadPassTimings.end();
    }

    /**
     * Prints the finished phase's console line. A command-started pass already told its sender, so the
     * line would repeat the same event from another channel and drops to the detail switch instead; a
     * pass started elsewhere (the public reload hook, the recipe editor) is only visible through it.
     */
    private void logReloadEvent(String key, Object... args) {
        if (reloadPassTimings.drivenByCommand()) {
            I18n.logDetail(DebugCategory.RELOAD, key, args);
        } else {
            I18n.logInfo(key, args);
        }
    }

    /** The phase figures of the running pass, in the order the report prints them. */
    public long[] reloadPhaseNanos() {
        return reloadPassTimings.phaseNanos();
    }

    /**
     * Total milliseconds the last reload's own pass occupied; the addon pass is reported separately.
     */
    public long reloadTotalMillis() {
        return reloadPassTimings.totalMillis();
    }

    /** Problems the last reload found: config type mismatches plus recipe parse/reconcile issues. */
    public int reloadIssueCount() {
        return configBootstrap.validationIssueCount() + RecipeFileLoader.reportedIssueCount();
    }

    /** Reloads on the recipe-state thread and reports only after the registration rounds publish. */
    public void reloadRecipeFiles(Consumer<Boolean> completion) {
        scheduler().run(() -> {
            if (!isEnabled() || craftEngineReadinessCoordinator == null) {
                if (completion != null) {
                    completion.accept(false);
                }
                return;
            }
            refreshAfterCraftEngineReload();
            craftEngineReadinessCoordinator.loadRecipesWhenReady("plugin.reloading_recipes", published -> {
                if (published) {
                    reportContentSummaryWhenReady();
                    notifyAddonsOfReload("reloadRecipes");
                    logReloadEvent("plugin.recipe_files_reloaded");
                }
                if (completion != null) {
                    completion.accept(published && RecipeFileLoader.reportedIssueCount() == 0);
                }
            });
        });
    }

    public void reloadRecipeFiles() {
        reloadRecipeFiles(null);
    }

    public void reloadAdvancements() {
        refreshAdvancementSystem(true);
        logReloadEvent("plugin.advancement_data_reloaded");
    }

    public void reloadTags() {
        CommonTagResolver.reload(this);
        // Re-read the c: members declared by CraftEngine item settings; they are not part of common-tags.yml.
        CraftEngineTagBridge.refresh(this);
        refreshTagDependentRecipes();
        // Refresh the exported vanilla-member tag data pack; Bukkit/Paper reloads it automatically.
        listeners.refreshTagDatapack();
        logReloadEvent("plugin.tags_reloaded");
    }

    /** Rebuilds recipe state after common-tag membership changes at runtime. */
    public void refreshTagDependentRecipes() {
        if (craftEngineReadinessCoordinator == null) {
            return;
        }
        scheduler().run(() -> {
            reloadRecipesWhenReady("plugin.reloading_recipes_after_tags");
            // The resolved tag/choice caches are stale the moment the tag registry changes. Loading recipes
            // does not populate them (the warm-up pass does), so drop them and rebuild them here: leaving the
            // clear as the last step would hand the entire tag resolution to the next player who opens the
            // recipe book instead of doing it on the reload that invalidated it.
            RecipeIngredientIcons.clearCaches();
            craftEngineReadinessCoordinator.rewarmRecipeIngredientIcons();
        });
    }

    // Loot injections are CraftEngine-native. /fd reload loot only removes the obsolete loot datapack
    // folder and is idempotent.
    public void reloadLootDatapack() {
        listeners.refreshLootDatapack();
    }

    // Installs farmersdelight_damage and migrates damage files out of the obsolete loot datapack.
    // Datapack writes require a server restart and are excluded from general reload passes.
    public void reloadDamageTypeDatapack() {
        if (!listeners.hasDamageTypeDatapack()) {
            I18n.logWarning("plugin.loot_datapack_not_ready");
            return;
        }
        listeners.refreshDamageTypeDatapack();
    }

    private void loadConfigs() {
        configAssembly.applyWithRollback();
    }

    void loadDebugFlags() {
        configAssembly.loadDebugFlags();
    }

    private Map<String, GuiConfig> loadCustomCookingPotGuiConfigs(YamlConfiguration config) {
        return configAssembly.loadCustomCookingPotGuiConfigs(config);
    }

    private CuttingBoardDisplayConfig createSkilletDisplayConfig() {
        return configAssembly.createSkilletDisplayConfig();
    }

    private CuttingBoardDisplayConfig createStoveDisplayConfig() {
        return configAssembly.createStoveDisplayConfig();
    }

    public ConfigurationSection getFirstConfigSection(String... paths) {
        return ConfigLookup.firstSection(getConfig(), paths);
    }

    public boolean getConfigBoolean(boolean defaultValue, String... paths) {
        return ConfigLookup.booleanValue(getConfig(), defaultValue, paths);
    }

    public double getConfigDouble(double defaultValue, String... paths) {
        return ConfigLookup.doubleValue(getConfig(), defaultValue, paths);
    }

    public int getConfigInt(int defaultValue, String... paths) {
        return ConfigLookup.intValue(getConfig(), defaultValue, paths);
    }

    public List<String> getConfigStringList(String... paths) {
        return ConfigLookup.stringList(getConfig(), paths);
    }

    public boolean isShowRecipeNameInProgressDisplay() {
        return stationSettings.showRecipeName();
    }

    public boolean isCookingPotProgressDisplayEnabled() {
        return stationSettings.progressDisplayEnabled();
    }

    public double getCookingPotProgressDisplayYOffset() {
        return stationSettings.progressYOffset();
    }

    public float getCookingPotProgressDisplayScale() {
        return stationSettings.progressScale();
    }

    public int getCookingPotProgressDisplayUpdateIntervalTicks() {
        return stationSettings.progressUpdateIntervalTicks();
    }

    public int getCookingPotProgressDisplayDisableAboveActivePots() {
        return stationSettings.progressDisableAboveActivePots();
    }

    public boolean isCuttingBoardOffhandInteractionsAllowed() {
        return stationSettings.interactionMode() == CuttingBoardInteractionMode.OFFHAND;
    }

    public boolean isCuttingBoardStackingEnabled() {
        return stationSettings.interactionMode() == CuttingBoardInteractionMode.STACKING;
    }

    public CuttingBoardInteractionMode getCuttingBoardInteractionMode() {
        return stationSettings.interactionMode();
    }

    public boolean isCuttingBoardRecipeOnlyPlacement() {
        return getConfig().getBoolean("cutting-board.recipe-only-placement", false);
    }

    public float getCuttingBoardFailVolume() {
        return stationSettings.failVolume();
    }

    public float getCuttingBoardFailPitch() {
        return stationSettings.failPitch();
    }

    public boolean isCuttingBoardDispenserBehaviorEnabled() {
        return getConfig().getBoolean("cutting-board.dispenser-behavior", true);
    }

    public boolean isCookingPotHopperInteractionsEnabled() {
        return stationSettings.cookingPotHopperAllowed();
    }

    public boolean isCookingPotPackContentsOnBreak() {
        return stationSettings.cookingPotPackContentsOnBreak();
    }

    public boolean shouldDropCookingPotVanillaExperience() {
        return getCookingPotExperienceRewardConfig().shouldDropVanillaExperience();
    }

    public void awardCookingPotSkillExperience(Player player, double baseExperience) {
        var config = getCookingPotExperienceRewardConfig();
        if (player == null || !Double.isFinite(baseExperience) || baseExperience <= 0.0D
                || (!config.shouldAwardAuraSkillsExperience() && !config.shouldAwardLevelerExperience())) return;
        try {
            var engine = getCraftEngine();
            LevelerExperienceRewards.award(config, baseExperience,
                    engine == null ? null : BukkitAdaptor.adapt(player),
                    engine == null ? null : engine.compatibilityManager(),
                    xp -> getAuraSkillsHook().addXp(player, xp),
                    error -> getLogger().fine(I18n.formatConsole("plugin.leveler_xp_failed", "error", error)));
        } catch (RuntimeException | LinkageError unavailable) {
            getLogger().fine(I18n.formatConsole("plugin.leveler_xp_failed", "error", unavailable.getMessage()));
        }
    }

    public void awardCraftingExperience(Player player, Location location, ItemStack result,
                                        double baseExperience, String source) {
        if (player == null || !Double.isFinite(baseExperience) || baseExperience < 0.0D) return;
        ItemStack resultCopy = result == null ? null : result.clone();
        Location locationCopy = location == null ? null : location.clone();
        dropCraftingExperience(locationCopy, baseExperience);
        // The station and taking player can have different Folia owners.
        scheduler().runForEntity(player, () -> {
            awardCookingPotSkillExperience(player, baseExperience);
            getServer().getPluginManager().callEvent(new ProfessionCookingExperienceEvent(
                    player.getUniqueId(), player.getName(), source, resultCopy,
                    (float) Math.min(Float.MAX_VALUE, baseExperience), locationCopy));
        });
    }

    public void dropCraftingExperience(Location location, double baseExperience) {
        if (location == null || location.getWorld() == null || !shouldDropCookingPotVanillaExperience()
                || !Double.isFinite(baseExperience) || baseExperience <= 0.0D) return;
        Location locationCopy = location.clone();
        scheduler().runAt(locationCopy, () -> {
            int exp = (int) Math.min(Integer.MAX_VALUE - 1.0D, Math.floor(baseExperience));
            double fraction = baseExperience - Math.floor(baseExperience);
            if (ThreadLocalRandom.current().nextDouble() < fraction) exp++;
            if (exp > 0) {
                int amount = exp;
                locationCopy.getWorld().spawn(locationCopy, ExperienceOrb.class, orb -> orb.setExperience(amount));
            }
        });
    }

    public AuraSkillsHook getAuraSkillsHook() {
        AuraSkillsHook hook = auraSkillsHook;
        if (hook == null) {
            synchronized (this) {
                hook = auraSkillsHook;
                if (hook == null) {
                    hook = new AuraSkillsHook(this);
                    auraSkillsHook = hook;
                }
            }
        }
        return hook;
    }

    private CookingPotExperienceRewardConfig getCookingPotExperienceRewardConfig() {
        if (cookingPotExperienceRewardConfig == null) {
            cookingPotExperienceRewardConfig = new CookingPotExperienceRewardConfig();
        }
        return cookingPotExperienceRewardConfig;
    }

    public boolean isCuttingBoardHopperInteractionsEnabled() {
        return stationSettings.cuttingBoardHopperAllowed();
    }

    public boolean isSkilletHopperInteractionsEnabled() {
        return stationSettings.skilletHopperAllowed();
    }

    public boolean isSkilletConductorsAllowed() {
        return stationSettings.skilletConductorsAllowed();
    }

    // One rule for every knife check, so the same item counts as a knife in every path: each identity the
    // stack carries (CraftEngine id, mmoitems:<TYPE>:<ID>, vanilla id) is looked up in knife-items.items,
    // then each of the item's tags against knife-items.tags. Taking the stack rather than a single id is
    // what lets a knife from MMOItems - which has no CraftEngine id - be recognized.
    public boolean isKnife(ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return false;
        }
        for (String id : ItemUtils.getItemIds(item)) {
            if (isKnifeItemId(id)) {
                return true;
            }
        }
        for (String tag : knifeSettings.tagIds()) {
            if (ItemUtils.matchesCustomOrVanillaTag(item, tag)) {
                return true;
            }
        }
        return false;
    }

    public boolean isKnifeItemId(String itemId) {
        if (itemId == null) {
            return false;
        }
        String id = itemId.toLowerCase(Locale.ROOT);
        KnifeSettings settings = knifeSettings;
        if (settings.itemIds().contains(id)) {
            return true;
        }
        // Knives registered by addons through the family tag registry (tag to members) are honored
        // wherever knife behavior is checked, so an addon adding its knives to farmersdelight:tools/knives
        // via its own tags.yml works as a cutting tool without editing the central knife-items config.
        if (KaleidoscopeCompat.isImportedKnife(id)) {
            return true;
        }
        Set<String> tags = CommonTagResolver.getTagsForItemId(id);
        for (String tag : settings.tagIds()) {
            if (tags.contains(tag)) {
                return true;
            }
        }
        return false;
    }

    public Set<String> getKnifeItemIds() {
        return knifeSettings.itemIds();
    }

    public Set<String> getKnifeTagIds() {
        return knifeSettings.tagIds();
    }

    public EnchantmentSettings getEnchantmentSettings() {
        return enchantmentSettings;
    }

    public boolean isBackstabEnchantmentEnabled() {
        return backstabEnchantmentEnabled;
    }

    public BukkitCraftEngine getCraftEngine() {
        return BukkitCraftEngine.instance();
    }

    /** Snapshots of one pack section, empty when the parser could not be registered. */
    public List<PackSections.Section> packSectionsOf(PackSection section) {
        PackSections parser = packSections;
        return parser == null ? List.of() : parser.sectionsOf(section);
    }

    /**
     * The advanced tag groups the packs declare, resolved into flat member lists, empty when the parser
     * could not be registered. Recipe readers publish this snapshot before they parse any ingredient, so an
     * advtag: reference resolves against the packs that are current rather than the previous load.
     */
    public AdvancedTagGroups advancedTagGroups() {
        PackSections parser = packSections;
        return parser == null ? AdvancedTagGroups.EMPTY : parser.advancedTagGroups();
    }

    public SchedulerAdapter scheduler() {
        if (scheduler == null) {
            throw new IllegalStateException("Scheduler is not available");
        }
        return scheduler;
    }

    public boolean isDebugEnabled() {
        return debugSettings.enabled();
    }

    public boolean isDebugEnabled(DebugCategory category) {
        return debugSettings.enabledFor(category);
    }

    public boolean isDebugEnabled(String category) {
        return debugSettings.enabledFor(category);
    }

    public KnifeDropHandler getKnifeDrops() {
        if (knifeDropHandler == null) {
            throw new IllegalStateException("Plugin is not enabled");
        }
        return knifeDropHandler;
    }

    // Null-tolerant accessors for the startup summary, which reads the managers while enable is still in
    // progress and must report a zero count rather than throw when one is not constructed yet.
    KnifeDropHandler getKnifeDropsOrNull() {
        return knifeDropHandler;
    }

    CookingPotRecipeManager getCookingPotRecipesOrNull() {
        return cookingPotRecipeManager;
    }

    CuttingBoardRecipeManager getCuttingBoardRecipesOrNull() {
        return cuttingBoardRecipeManager;
    }

    HorseFeedTemptListener getHorseFeedTemptListener() {
        return listeners.horseFeedTemptListener();
    }

    RopeBlockListener getRopeBlockListener() {
        return listeners.ropeBlockListener();
    }

    public CookingPotRecipeManager getCookingPotRecipes() {
        if (cookingPotRecipeManager == null) {
            throw new IllegalStateException("Plugin is not enabled");
        }
        return cookingPotRecipeManager;
    }

    public CuttingBoardRecipeManager getCuttingBoardRecipes() {
        if (cuttingBoardRecipeManager == null) {
            throw new IllegalStateException("Plugin is not enabled");
        }
        return cuttingBoardRecipeManager;
    }

    /** Addons' cutting-board right-click handlers, tried in registration order until one consumes. */
    public void registerCuttingBoardInteractionHandler(CuttingBoardInteractionHandler handler) {
        if (handler != null && !cuttingBoardInteractionHandlers.contains(handler)) {
            cuttingBoardInteractionHandlers.add(handler);
        }
    }

    public void unregisterCuttingBoardInteractionHandler(CuttingBoardInteractionHandler handler) {
        cuttingBoardInteractionHandlers.remove(handler);
    }

    public List<CuttingBoardInteractionHandler> getCuttingBoardInteractionHandlers() {
        return Collections.unmodifiableList(cuttingBoardInteractionHandlers);
    }

    volatile CuttingBoardSounds cuttingBoardSounds = CuttingBoardSounds.defaults();

    public CuttingBoardSounds getCuttingBoardSounds() {
        return cuttingBoardSounds;
    }

    public HeatSourceConfig getHeatSourceConfig() {
        if (heatSourceConfig == null) {
            heatSourceConfig = new HeatSourceConfig();
        }
        return heatSourceConfig;
    }

    public GuiConfig getCookingPotGuiConfig() {
        if (cookingPotGuiConfig == null) {
            cookingPotGuiConfig = GuiConfig.createDefault();
        }
        return cookingPotGuiConfig;
    }

    public GuiConfig getCookingPotGuiConfig(String customId) {
        if (customId == null || customId.isBlank()) {
            return getCookingPotGuiConfig();
        }
        GuiConfig customConfig = customCookingPotGuiConfigs.get(customId);
        return customConfig != null ? customConfig : getCookingPotGuiConfig();
    }

    /** Resolves cooking-pot GUI items during warmup so the first open does not build them on the main thread. */
    public void warmCookingPotGuiConfigs() {
        getCookingPotGuiConfig().warmItems();
        for (GuiConfig config : customCookingPotGuiConfigs.values()) {
            config.warmItems();
        }
    }

    public ConfigurationSection getRecipeViewGuiSection() {
        if (guiConfig == null) {
            guiConfig = configFiles.loadGui();
        }
        return guiConfig.getConfigurationSection("recipe-view-gui");
    }

    public ConfigurationSection getRecipeBookGuiSection() {
        if (guiConfig == null) {
            guiConfig = configFiles.loadGui();
        }
        return guiConfig.getConfigurationSection("recipe-book-gui");
    }


    public StrawDropConfig getStrawDropConfig() {
        if (strawDropConfig == null) {
            strawDropConfig = new StrawDropConfig();
        }
        return strawDropConfig;
    }

    public PetFoodConfig getPetFoodConfig() {
        if (petFoodConfig == null) {
            petFoodConfig = new PetFoodConfig();
            PetFoodConfig.setLogger(getLogger());
        }
        return petFoodConfig;
    }

    public ContainerReturnConfig getContainerReturnConfig() {
        if (containerReturnConfig == null) {
            containerReturnConfig = new ContainerReturnConfig();
        }
        return containerReturnConfig;
    }

    public CuttingBoardDisplayConfig getCuttingBoardDisplayConfig() {
        if (cuttingBoardDisplayConfig == null) {
            cuttingBoardDisplayConfig = new CuttingBoardDisplayConfig();
        }
        return cuttingBoardDisplayConfig;
    }

    public CuttingBoardDisplayConfig getSkilletDisplayConfig() {
        if (skilletDisplayConfig == null) {
            skilletDisplayConfig = createSkilletDisplayConfig();
        }
        return skilletDisplayConfig;
    }

    public CuttingBoardDisplayConfig getStoveDisplayConfig() {
        if (stoveDisplayConfig == null) {
            stoveDisplayConfig = createStoveDisplayConfig();
        }
        return stoveDisplayConfig;
    }

    public TrayManager getTrayManager() {
        return trayManager;
    }

    public HandleManager getHandleManager() {
        return handleManager;
    }

    /** Null-tolerant accessor for reload paths that run before the manager exists (or after it is gone). */
    BuffBossbarManager getBuffBossbarManagerOrNull() {
        return buffSystem.bossbarManagerOrNull();
    }

    public StoveManager getStoveManager() {
        return stoveManager;
    }

    public SkilletManager getSkilletManager() {
        return skilletManager;
    }

    public Set<Integer> collectLiveDisplayIds() {
        Set<Integer> liveIds = new HashSet<>();
        if (stoveManager != null) {
            stoveManager.collectLiveDisplayIds(liveIds);
        }
        if (skilletManager != null) {
            skilletManager.collectLiveDisplayIds(liveIds);
        }
        CuttingBoardBlockBehavior.collectLiveDisplayIds(liveIds);
        CookingPotBlockBehavior.collectLiveDisplayIds(liveIds);
        // Addons that hold their displays in a DisplayGroup are covered here, so they need no
        // FarmersDelightCollectLiveDisplaysEvent listener of their own. That event still fires for addons
        // tracking raw handles themselves.
        DisplayGroup.collectLiveHandles(liveIds);
        return liveIds;
    }

    public AdvancementManager getAdvancementManager() {
        return advancementSystem.manager();
    }

    public AddonAdvancementRegistry getAddonAdvancementRegistry() {
        return advancementSystem.addonRegistry();
    }

    public FoodEatListener getFoodEatListener() {
        return listeners.foodEatListener();
    }

    public RecipeDiscoveryManager getRecipeDiscoveryManager() {
        return recipeDiscoveryManager;
    }

    public SpecialRecipeRegistry getSpecialRecipeRegistry() {
        return specialRecipeRegistry;
    }

    public ItemDisplayManager getItemDisplayManager() {
        return itemDisplayManager;
    }

    public float getSkilletDisplayScale() {
        return stationSettings.skilletDisplayScale();
    }

    public float getStoveDisplayScale() {
        return stationSettings.stoveDisplayScale();
    }



    private void logStartupSummary() {
        logConfigSummary(I18n.formatConsole("plugin.startup_config"));
        // The one thing the version check may add to a startup: a warning when CraftEngine is older than the
        // verified floor or its version cannot be read. A supported version stays completely silent.
        new StartupVersionBanner(getLogger()::warning).warnIfUnsupported(resolveCraftEngineVersion());
    }

    /**
     * The scheduler, mode and hopper settings, at startup-detail level: a normal boot does not dump every
     * setting, the summary line carries the versions and the counts that matter, and this stays one turn of the
     * startup debug category away.
     */
    private void logConfigSummary(String label) {
        I18n.logDetail(DebugCategory.STARTUP, "plugin.config_summary",
                "label", label,
                "scheduler", scheduler != null && scheduler.isFolia() ? "folia" : "bukkit",
                "mode", stationSettings.interactionMode().configKey(),
                "hopper", stationSettings.hopperEnabled(),
                "cooking_pot_hopper", stationSettings.cookingPotHopperEnabled(),
                "cutting_board_hopper", stationSettings.cuttingBoardHopperEnabled(),
                "skillet_hopper", stationSettings.skilletHopperEnabled(),
                "advancements", advancementSystem.isEnabled());
    }

    /**
     * The running CraftEngine version: its public API first, then the plugin description, and null when neither
     * can be read (the summary then says unknown and the warning explains it). CraftEngine is a required
     * dependency that loads before this plugin, so the API call is normally safe; it stays guarded because a
     * CraftEngine that has not enabled yet throws instead of answering, and a version line must never be the
     * reason a plugin fails to enable.
     */
    String resolveCraftEngineVersion() {
        try {
            BukkitCraftEngine craftEngine = BukkitCraftEngine.instance();
            String fromApi = craftEngine == null ? null : craftEngine.pluginVersion();
            if (fromApi != null && !fromApi.isBlank()) {
                return fromApi;
            }
        } catch (RuntimeException | LinkageError notReady) {
            // Fall through to the plugin description.
        }
        Plugin craftEngine = getServer().getPluginManager().getPlugin(HOST_PLUGIN_NAME);
        if (craftEngine == null) {
            return null;
        }
        String fromDescription = craftEngine.getPluginMeta().getVersion();
        return fromDescription == null || fromDescription.isBlank() ? null : fromDescription;
    }

    public TickManager getTickManager() {
        return tickManager;
    }

    public World getPrimaryWorld() {
        return primaryWorldResolver.resolve();
    }

    boolean resolveBackstabbingCompatibility(EnchantmentSettings settings) {
        return settings.isBackstabbingConfigured();
    }

    /**
     * No hard-coded or configured plugin list — it detects the conflict itself, two ways: first any enabled
     * plugin other than this one that hooks the enchanting-table offer event (catches lore/handler-based
     * systems that register no real enchantments), then any enchantment registered outside the minecraft:
     * and farmersdelight: namespaces (catches registry-based enchant plugins and custom-enchant datapacks).
     * Startup plugin-enable order is not guaranteed, so the handler-list side is only reliable once every
     */
    String detectEnchantmentTableConflict() {
        for (RegisteredListener listener : PrepareItemEnchantEvent.getHandlerList().getRegisteredListeners()) {
            Plugin other = listener.getPlugin();
            // CraftEngine is the required host, not a competing enchantment system: it hooks this event to manage
            // enchanting of its own custom items and is always present, so treating it as a conflict would disable
            // the feature on every install. Skip it (and its craftengine: namespace below) the same way the plugin skips
            // ourselves; any genuine third-party enchant plugin is still caught.
            if (other != this && other.isEnabled() && !HOST_PLUGIN_NAME.equals(other.getName())) {
                return other.getName();
            }
        }
        return null;
    }

    /**
     * Ids this plugin's own enchant datapack declares: the configured backstabbing id plus every addon
     * definition written through FarmersDelightEnchantments. Reading the files avoids depending on the
     * API registry, which an addon only fills during its own enable.
     */
    private Set<String> managedEnchantmentIds() {
        Set<String> ids = new HashSet<>();
        Path root;
        try {
            root = DatapackSupport.managedPack(getDataFolder().toPath(), FarmersDelightDatapacks.ENCHANT_PACK);
        } catch (RuntimeException ignored) {
            return ids;
        }
        Path data = root.resolve("data");
        if (!Files.isDirectory(data)) {
            return ids;
        }
        try (DirectoryStream<Path> namespaces = Files.newDirectoryStream(data)) {
            for (Path namespace : namespaces) {
                Path enchantmentDir = namespace.resolve("enchantment");
                if (!Files.isDirectory(enchantmentDir)) {
                    continue;
                }
                String namespaceName = namespace.getFileName().toString();
                try (DirectoryStream<Path> files = Files.newDirectoryStream(enchantmentDir, "*.json")) {
                    for (Path file : files) {
                        String name = file.getFileName().toString();
                        ids.add(namespaceName + ":" + name.substring(0, name.length() - ".json".length()));
                    }
                }
            }
        } catch (IOException ignored) {
            // Unreadable directory: fall back to the registry-based answer for this pass.
        }
        return ids;
    }

    /**
     * Enchantments registered outside the namespaces this plugin, CraftEngine and vanilla own.
     *
     * One entry here is not a conflict on its own: content plugins routinely register a single enchantment of
     * their own (a maid's debuff, a mod's utility enchant), and treating that as a competing enchantment system
     * silently removed the backstab enchant from every knife on such a server. The list is reported, and it only
     * disables the enchant when enchantments.compatibility.disable-on-custom-enchantments asks for it.
     *
     * @return namespace (count) entries, empty when nothing foreign is registered
     */
    List<String> detectForeignEnchantments() {
        Map<String, Integer> counts = new TreeMap<>();
        // Addon enchantments are registered through the API in the addon's own onEnable, which runs after this
        // plugin's enable pass. On the second and later boots the registry already holds them, so the id set and
        // the managed datapack's own declarations are the reliable "ours, not foreign" answer.
        Set<String> owned = managedEnchantmentIds();
        EnchantmentSettings current = getEnchantmentSettings();
        String backstabId = current == null ? null : current.backstabbing().id();
        var enchantRegistry = RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT);
        for (Enchantment enchantment : enchantRegistry) {
            NamespacedKey key = enchantRegistry.getKey(enchantment);
            if (key != null && !"minecraft".equals(key.getNamespace())
                    && !"farmersdelight".equals(key.getNamespace())
                    && !"craftengine".equals(key.getNamespace())
                    && !FarmersDelightEnchantments.isRegistered(key.asString())
                    && !owned.contains(key.asString())
                    && !key.asString().equals(backstabId)) {
                counts.merge(key.getNamespace(), 1, Integer::sum);
            }
        }
        List<String> described = new ArrayList<>(counts.size());
        counts.forEach((namespace, count) -> described.add(namespace + " (" + count + ")"));
        return described;
    }

    /**
     * conflicting plugin that enabled after this one during boot. Stands down only the custom backstab enchant
     * (the knife/skillet enchant filter stays active so the CraftEngine knives remain enchantable) and reloads
     * its listeners if a conflict is now present and the admin has not opted out. No-op once backstab is already
     */
    public void recheckEnchantmentConflict() {
        EnchantmentSettings current = enchantmentSettings;
        if (current == null || !current.autoDisableOnConflict() || !backstabEnchantmentEnabled) {
            return;
        }
        String conflict = detectEnchantmentTableConflict();
        if (conflict != null) {
            I18n.logWarning("plugin.backstab_disabled_conflict", "conflict", conflict);
        } else if (current.disableOnCustomEnchantments()) {
            // Strict mode: a plugin that registered enchantments mid-session counts the same way it does when
            // the config is first read.
            List<String> foreign = detectForeignEnchantments();
            if (foreign.isEmpty()) {
                return;
            }
            I18n.logWarning("plugin.backstab_disabled_custom_enchantments", "enchantments",
                    String.join(", ", foreign));
        } else {
            return;
        }
        backstabEnchantmentEnabled = false;
        listeners.disableBackstabOnConflict(current);
    }

    /** Re-writes the enchantment datapack, including addon enchants registered through the API, and
     *  reloads the knife/skillet candidate pool so a newly-registered addon enchant is offered. Called by
     *  FarmersDelightEnchantments.register / addToPool from an addon's onEnable. A datapack registry object
     *  still needs a server restart to become usable — the installer prints its own banner. */
    public void refreshEnchantSystem() {
        if (getServer().isStopping()) return; // Keep addon definitions cached for the next bootstrap.
        listeners.refreshEnchantmentFallback();
        listeners.reloadEnchantCandidates();
    }

}
