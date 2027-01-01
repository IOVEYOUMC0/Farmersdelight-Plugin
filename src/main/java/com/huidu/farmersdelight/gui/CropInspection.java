package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.block.FarmersDelightCrops;
import com.huidu.farmersdelight.api.block.CropSnapshot;
import com.huidu.farmersdelight.api.util.PerformanceProbe;
import com.huidu.farmersdelight.block.behavior.RopeBlockBehavior;
import com.huidu.farmersdelight.block.behavior.SeasonCropBehavior;
import com.huidu.farmersdelight.block.behavior.TallCropBlockBehavior;
import com.huidu.farmersdelight.block.behavior.TomatoVineBlockBehavior;
import com.huidu.farmersdelight.util.CustomBlockUtils;
import com.huidu.farmersdelight.util.Constants;
import com.huidu.farmersdelight.util.RiceCropRules;
import com.huidu.farmersdelight.util.SoilRuleSupport;
import com.huidu.farmersdelight.util.compat.ProtectionChecks;
import net.kyori.adventure.text.Component;
import net.momirealms.craftengine.core.block.ImmutableBlockState;
import net.momirealms.craftengine.core.util.Key;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.huidu.farmersdelight.gui.StationInspection.text;

final class CropInspection {
    private static final List<String> SEASONS = List.of("SPRING", "SUMMER", "FALL", "WINTER");
    private CropInspection() {}

    static boolean show(FarmersDelightPlugin plugin, Player player, Block block, ImmutableBlockState state) {
        if (state == null && block.getType().isAir()) return false;
        try (var ignored = PerformanceProbe.begin(PerformanceProbe.Operation.CROP_INSPECTION)) {
            var tall = TallCropBlockBehavior.getBehavior(state);
            boolean vine = CustomBlockUtils.hasBehavior(state, TomatoVineBlockBehavior.class);
            var flag = vine ? ProtectionChecks.Feature.TOMATO : tall != null ? ProtectionChecks.Feature.RICE : null;
            if (!allowed(player, block, flag)) return false;
            var crop = snapshot(block);
            if (crop == null || CustomBlockUtils.getStateIfResident(block) != state) return false;
            boolean upper = tall != null && tall.isUpperHalf(state);
            // Harvestability belongs to the upper half. A fully grown lower stalk may still have a
            // young head, or no head at all. Never read or advertise an unrelated block above it.
            if (tall != null && !upper && block.getY() + 1 < block.getWorld().getMaxHeight()) {
                Block above = block.getRelative(0, 1, 0);
                if (allowed(player, above, flag)) {
                    var aboveState = CustomBlockUtils.getStateIfResident(above);
                    if (TallCropBlockBehavior.getBehavior(aboveState) == tall && tall.isUpperHalf(aboveState)) {
                        var head = snapshot(above);
                        if (samePlant(crop, head)) {
                            crop = head;
                            upper = true;
                            block = above;
                            state = aboveState;
                        }
                    }
                }
            }
            Component header = text(player, "crop").append(Component.text(crop.blockId()));
            if (tall != null) header = header.appendSpace().append(text(player, upper ? "upper" : "lower"));
            if (crop.age() >= 0) header = header.appendSpace().append(Component.text(
                    crop.maxAge() < 0 ? String.valueOf(crop.age()) : crop.age() + "/" + crop.maxAge()));
            player.sendMessage(header.appendSpace().append(text(player, crop.mature() ? "ready" : "growing")));
            Key soilId = null;
            boolean inspectedSoil = false;
            int below = upper ? -2 : -1;
            if (block.getY() + below >= block.getWorld().getMinHeight()) {
                Block soil = block.getRelative(0, below, 0);
                if (allowed(player, soil, flag)) {
                    inspectedSoil = true;
                    String custom = CustomBlockUtils.getId(CustomBlockUtils.getStateIfResident(soil));
                    if (custom != null) soilId = Key.of(custom);
                    Component soilLine = text(player, "soil").append(custom == null
                            ? Component.translatable(soil.getType().translationKey()) : Component.text(custom));
                    if (tall != null) {
                        boolean valid = RiceCropRules.isValidSoil(soil, state.owner().value().id());
                        soilLine = soilLine.appendSpace().append(text(player, valid ? "suitable" : "unsuitable"));
                    }
                    player.sendMessage(soilLine);
                }
            }
            if (tall != null) {
                String examples = soilExamples(TallCropBlockBehavior.getSoilRules(state.owner().value().id()));
                if (!examples.isEmpty()) player.sendMessage(text(player, "plant_on").append(Component.text(examples)));
                if (Constants.BLOCK_RICE.equals(crop.blockId())) player.sendMessage(text(player, "rice_water"));
                if (!upper) player.sendMessage(text(player, "headroom"));
            }
            if (vine) {
                boolean attached = false;
                if (block.getY() + 1 < block.getWorld().getMaxHeight()) {
                    Block above = block.getRelative(0, 1, 0);
                    attached = allowed(player, above, flag) && CustomBlockUtils.hasBehavior(
                            CustomBlockUtils.getStateIfResident(above), RopeBlockBehavior.class);
                }
                player.sendMessage(text(player, attached ? "rope_present" : "rope"));
            }
            var nativeCrop = CustomBlockUtils.cropBehavior(state);
            if (nativeCrop != null || tall != null) {
                boolean bone = tall != null ? tall.acceptsBoneMeal() : nativeCrop.isBoneMealTarget;
                String light = tall != null ? "≥ " + tall.minimumGrowLight()
                        : nativeCrop.minGrowLight + "–" + nativeCrop.maxGrowLight;
                player.sendMessage(text(player, "light").append(Component.text(light)).appendSpace()
                        .append(text(player, boneKey(vine, bone))));
                var behavior = CustomBlockUtils.getBehavior(state, SeasonCropBehavior.class);
                if (behavior != null && behavior.crop() != nativeCrop) behavior = null;
                if (behavior != null && behavior.usesSoil() && !inspectedSoil) return true;
                if (behavior != null && SeasonCropBehavior.usesCalendar(state)) {
                    var now = plugin.cropSeasons().seasonOf(block.getWorld());
                    if (now == null) player.sendMessage(text(player, "base_rate")
                            .append(Component.text(rate(behavior.growthRate(null, soilId)))));
                    Component line = text(player, "season");
                    for (String season : SEASONS) {
                        if (season.equals(now)) line = line.append(Component.text("▸"));
                        double speed = behavior.growthRate(season, soilId);
                        line = line.append(text(player, season.toLowerCase(Locale.ROOT))).append(
                                speed == 0 ? text(player, "paused") : Component.text(" ×" + rate(speed) + " "));
                    }
                    player.sendMessage(line);
                } else if (tall != null && tall.usesVanillaGrowth()) {
                    player.sendMessage(text(player, "soil_growth"));
                } else {
                    double speed = tall != null ? tall.naturalGrowthSpeed()
                            : behavior != null ? behavior.growthRate(null, soilId) : nativeCrop.growSpeed;
                    if (Double.isFinite(speed) && speed >= 0) {
                        player.sendMessage(text(player, "rate").append(Component.text(rate(speed))));
                    }
                }
            }
            return true;
        }
    }

    private static CropSnapshot snapshot(Block block) {
        try {
            return FarmersDelightCrops.snapshot(block);
        } catch (RuntimeException | LinkageError unavailable) {
            // An addon can fail while reporting its age or maturity after its rule already matched.
            return null;
        }
    }

    private static boolean allowed(Player player, Block block, ProtectionChecks.Feature flag) {
        return ProtectionChecks.canUse(player, block, flag) && ProtectionChecks.canBuild(player, block, flag);
    }

    static boolean samePlant(CropSnapshot lower, CropSnapshot candidate) {
        return candidate != null && lower.tall() && candidate.tall() && lower.blockId().equals(candidate.blockId());
    }

    static String boneKey(boolean vine, boolean enabled) {
        // The vine behavior handles bone meal even when the underlying CE budding crop opts out.
        return vine ? "bone_vine" : enabled ? "bone" : "no_bone";
    }

    static String rate(double value) {
        return BigDecimal.valueOf(value).round(MathContext.DECIMAL32).stripTrailingZeros().toPlainString();
    }

    static String soilExamples(SoilRuleSupport.SoilRules rules) {
        if (rules == null || !rules.isConfigured()) return "";
        // A state-specific soil must not be simplified to its base material.
        return Stream.of(rules.tags().stream().map(key -> "#" + key), rules.customBlockIds().stream(),
                        rules.materials().stream().map(material -> material.getKey().toString()))
                .flatMap(stream -> stream).limit(6).sorted().collect(Collectors.joining(", "));
    }
}
