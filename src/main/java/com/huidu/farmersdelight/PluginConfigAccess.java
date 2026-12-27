package com.huidu.farmersdelight;

import com.huidu.farmersdelight.api.block.CuttingBoardInteractionMode;
import com.huidu.farmersdelight.config.ConfigLookup;
import com.huidu.farmersdelight.config.ContainerReturnConfig;
import com.huidu.farmersdelight.config.CookingPotExperienceRewardConfig;
import com.huidu.farmersdelight.config.CuttingBoardDisplayConfig;
import com.huidu.farmersdelight.config.CuttingBoardSounds;
import com.huidu.farmersdelight.config.DebugCategory;
import com.huidu.farmersdelight.config.DebugSettings;
import com.huidu.farmersdelight.config.HeatSourceConfig;
import com.huidu.farmersdelight.config.KnifeSettings;
import com.huidu.farmersdelight.config.RecipeModules;
import com.huidu.farmersdelight.config.PetFoodConfig;
import com.huidu.farmersdelight.config.StationSettings;
import com.huidu.farmersdelight.config.StrawDropConfig;
import com.huidu.farmersdelight.gui.GuiCacheInvalidator;
import com.huidu.farmersdelight.gui.GuiConfig;
import com.huidu.farmersdelight.gui.editor.RecipeEditorView;
import com.huidu.farmersdelight.util.CommonTagResolver;
import com.huidu.farmersdelight.util.ItemUtils;
import com.huidu.farmersdelight.util.compat.KaleidoscopeCompat;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Owns the plugin's loaded config snapshots and the accessors that read them. */
final class PluginConfigAccess {

    private final FarmersDelightPlugin plugin;

    volatile HeatSourceConfig heatSourceConfig;
    volatile GuiConfig cookingPotGuiConfig;
    volatile Map<String, GuiConfig> customCookingPotGuiConfigs = Map.of();
    volatile YamlConfiguration guiConfig;
    volatile YamlConfiguration dropsConfig;
    volatile YamlConfiguration buffConfig = new YamlConfiguration();
    volatile StrawDropConfig strawDropConfig;
    volatile PetFoodConfig petFoodConfig;
    volatile ContainerReturnConfig containerReturnConfig;
    volatile CuttingBoardDisplayConfig cuttingBoardDisplayConfig;
    volatile CuttingBoardDisplayConfig skilletDisplayConfig;
    volatile CuttingBoardDisplayConfig stoveDisplayConfig;
    volatile CookingPotExperienceRewardConfig cookingPotExperienceRewardConfig;
    volatile StationSettings stationSettings;
    volatile KnifeSettings knifeSettings = new KnifeSettings(Set.of(), Set.of());
    volatile DebugSettings debugSettings = new DebugSettings(false, Set.of());
    volatile CuttingBoardSounds cuttingBoardSounds = CuttingBoardSounds.defaults();

    PluginConfigAccess(FarmersDelightPlugin plugin) {
        this.plugin = plugin;
    }

    ConfigurationSection firstSection(String... paths) {
        return ConfigLookup.firstSection(plugin.getConfig(), paths);
    }

    ConfigurationSection firstBuffSection(String... paths) {
        return ConfigLookup.firstSection(buffConfig, paths);
    }

    boolean booleanValue(boolean defaultValue, String... paths) {
        return ConfigLookup.booleanValue(plugin.getConfig(), defaultValue, paths);
    }

    boolean buffBooleanValue(boolean defaultValue, String... paths) {
        return ConfigLookup.booleanValue(buffConfig, defaultValue, paths);
    }

    double doubleValue(double defaultValue, String... paths) {
        return ConfigLookup.doubleValue(plugin.getConfig(), defaultValue, paths);
    }

    double buffDoubleValue(double defaultValue, String... paths) {
        return ConfigLookup.doubleValue(buffConfig, defaultValue, paths);
    }

    int intValue(int defaultValue, String... paths) {
        return ConfigLookup.intValue(plugin.getConfig(), defaultValue, paths);
    }

    int buffIntValue(int defaultValue, String... paths) {
        return ConfigLookup.intValue(buffConfig, defaultValue, paths);
    }

    List<String> stringList(String... paths) {
        return ConfigLookup.stringList(plugin.getConfig(), paths);
    }

    boolean showRecipeName() {
        return stationSettings.showRecipeName();
    }

    boolean progressDisplayEnabled() {
        return stationSettings.progressDisplayEnabled();
    }

    double progressYOffset() {
        return stationSettings.progressYOffset();
    }

    float progressScale() {
        return stationSettings.progressScale();
    }

    int progressUpdateIntervalTicks() {
        return stationSettings.progressUpdateIntervalTicks();
    }

    int progressDisableAboveActivePots() {
        return stationSettings.progressDisableAboveActivePots();
    }

    boolean offhandInteractionsAllowed() {
        return stationSettings.interactionMode() == CuttingBoardInteractionMode.OFFHAND;
    }

    boolean stackingEnabled() {
        return stationSettings.interactionMode() == CuttingBoardInteractionMode.STACKING;
    }

    CuttingBoardInteractionMode interactionMode() {
        return stationSettings.interactionMode();
    }

    boolean recipeOnlyPlacement() {
        return plugin.getConfig().getBoolean("cutting-board.recipe-only-placement", false);
    }

    float failVolume() {
        return stationSettings.failVolume();
    }

    float failPitch() {
        return stationSettings.failPitch();
    }

    boolean dispenserBehaviorEnabled() {
        return plugin.getConfig().getBoolean("cutting-board.dispenser-behavior", true);
    }

    boolean cookingPotHopperAllowed() {
        return stationSettings.cookingPotHopperAllowed();
    }

    boolean cookingPotPackContentsOnBreak() {
        return stationSettings.cookingPotPackContentsOnBreak();
    }

    boolean cuttingBoardHopperAllowed() {
        return stationSettings.cuttingBoardHopperAllowed();
    }

    boolean skilletHopperAllowed() {
        return stationSettings.skilletHopperAllowed();
    }

    boolean skilletConductorsAllowed() {
        return stationSettings.skilletConductorsAllowed();
    }

    boolean shouldDropVanillaExperience() {
        return experienceReward().shouldDropVanillaExperience();
    }

    CookingPotExperienceRewardConfig experienceReward() {
        CookingPotExperienceRewardConfig current = cookingPotExperienceRewardConfig;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            current = cookingPotExperienceRewardConfig;
            if (current == null) {
                current = new CookingPotExperienceRewardConfig();
                cookingPotExperienceRewardConfig = current;
            }
            return current;
        }
    }

    boolean isKnife(ItemStack item) {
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

    boolean isKnifeItemId(String itemId) {
        if (itemId == null) {
            return false;
        }
        String id = itemId.toLowerCase(Locale.ROOT);
        KnifeSettings settings = knifeSettings;
        if (settings.itemIds().contains(id)) {
            return true;
        }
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

    Set<String> knifeItemIds() {
        return knifeSettings.itemIds();
    }

    Set<String> knifeTagIds() {
        return knifeSettings.tagIds();
    }

    boolean debugEnabled() {
        return debugSettings.enabled();
    }

    boolean debugEnabled(DebugCategory category) {
        return debugSettings.enabledFor(category);
    }

    boolean debugEnabled(String category) {
        return debugSettings.enabledFor(category);
    }

    CuttingBoardSounds cuttingBoardSounds() {
        return cuttingBoardSounds;
    }

    HeatSourceConfig heatSource() {
        HeatSourceConfig current = heatSourceConfig;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            current = heatSourceConfig;
            if (current == null) {
                current = new HeatSourceConfig();
                heatSourceConfig = current;
            }
            return current;
        }
    }

    GuiConfig cookingPotGui() {
        GuiConfig current = cookingPotGuiConfig;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            current = cookingPotGuiConfig;
            if (current == null) {
                current = GuiConfig.createDefault();
                cookingPotGuiConfig = current;
            }
            return current;
        }
    }

    GuiConfig cookingPotGui(String customId) {
        if (customId == null || customId.isBlank()) {
            return cookingPotGui();
        }
        GuiConfig customConfig = customCookingPotGuiConfigs.get(customId);
        return customConfig != null ? customConfig : cookingPotGui();
    }

    void warmCookingPotGuis() {
        cookingPotGui().warmItems();
        for (GuiConfig config : customCookingPotGuiConfigs.values()) {
            config.warmItems();
        }
    }

    ConfigurationSection recipeViewGuiSection() {
        return loadGuiIfNeeded().getConfigurationSection("recipe-view-gui");
    }

    ConfigurationSection recipeBookGuiSection() {
        return loadGuiIfNeeded().getConfigurationSection("recipe-book-gui");
    }

    private YamlConfiguration loadGuiIfNeeded() {
        YamlConfiguration current = guiConfig;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            current = guiConfig;
            if (current == null) {
                current = plugin.configFiles.loadGui();
                guiConfig = current;
            }
            return current;
        }
    }

    StrawDropConfig strawDrop() {
        StrawDropConfig current = strawDropConfig;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            current = strawDropConfig;
            if (current == null) {
                current = new StrawDropConfig();
                strawDropConfig = current;
            }
            return current;
        }
    }

    PetFoodConfig petFood() {
        PetFoodConfig current = petFoodConfig;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            current = petFoodConfig;
            if (current == null) {
                current = new PetFoodConfig();
                PetFoodConfig.setLogger(plugin.getLogger());
                petFoodConfig = current;
            }
            return current;
        }
    }

    ContainerReturnConfig containerReturn() {
        ContainerReturnConfig current = containerReturnConfig;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            current = containerReturnConfig;
            if (current == null) {
                current = new ContainerReturnConfig();
                containerReturnConfig = current;
            }
            return current;
        }
    }

    CuttingBoardDisplayConfig cuttingBoardDisplay() {
        CuttingBoardDisplayConfig current = cuttingBoardDisplayConfig;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            current = cuttingBoardDisplayConfig;
            if (current == null) {
                current = new CuttingBoardDisplayConfig();
                cuttingBoardDisplayConfig = current;
            }
            return current;
        }
    }

    CuttingBoardDisplayConfig skilletDisplay() {
        CuttingBoardDisplayConfig current = skilletDisplayConfig;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            current = skilletDisplayConfig;
            if (current == null) {
                current = plugin.configAssembly().createSkilletDisplayConfig();
                skilletDisplayConfig = current;
            }
            return current;
        }
    }

    CuttingBoardDisplayConfig stoveDisplay() {
        CuttingBoardDisplayConfig current = stoveDisplayConfig;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            current = stoveDisplayConfig;
            if (current == null) {
                current = plugin.configAssembly().createStoveDisplayConfig();
                stoveDisplayConfig = current;
            }
            return current;
        }
    }

    float skilletDisplayScale() {
        return stationSettings.skilletDisplayScale();
    }

    float stoveDisplayScale() {
        return stationSettings.stoveDisplayScale();
    }

    void reloadGui() {
        guiConfig = plugin.configFiles.loadGui();
        ConfigurationSection cookingPotSection = guiConfig.getConfigurationSection("cooking-pot-gui");
        cookingPotGuiConfig = cookingPotSection != null
                ? GuiConfig.fromConfig(cookingPotSection)
                : GuiConfig.createDefault();
        customCookingPotGuiConfigs = Map.copyOf(plugin.configAssembly().loadCustomCookingPotGuiConfigs(guiConfig));
        RecipeEditorView.reloadGui(guiConfig);
        GuiCacheInvalidator.clearConfigCachesAndCloseOpenGuis();
    }

    void clearRuntimeSettings() {
        RecipeModules.reset();
        heatSourceConfig = null;
        cookingPotGuiConfig = null;
        cookingPotExperienceRewardConfig = null;
        dropsConfig = null;
        strawDropConfig = null;
    }
}
