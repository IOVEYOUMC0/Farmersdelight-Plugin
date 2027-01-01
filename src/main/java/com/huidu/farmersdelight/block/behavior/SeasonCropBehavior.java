package com.huidu.farmersdelight.block.behavior;

import com.huidu.farmersdelight.api.config.BehaviorArgRecorder;
import com.huidu.farmersdelight.compat.CropSeasons;
import com.huidu.farmersdelight.util.compat.CraftEngineAdapter;
import net.momirealms.craftengine.bukkit.block.behavior.BukkitBlockBehavior;
import net.momirealms.craftengine.bukkit.block.behavior.CropBlockBehavior;
import net.momirealms.craftengine.bukkit.util.BlockStateUtils;
import net.momirealms.craftengine.bukkit.util.LocationUtils;
import net.momirealms.craftengine.core.block.ImmutableBlockState;
import net.momirealms.craftengine.core.block.UpdateFlags;
import net.momirealms.craftengine.core.block.behavior.BlockBehaviorFactory;
import net.momirealms.craftengine.core.block.behavior.BonemealableBlock;
import net.momirealms.craftengine.core.block.behavior.RandomTickBlock;
import net.momirealms.craftengine.core.entity.player.InteractionResult;
import net.momirealms.craftengine.core.util.Key;
import net.momirealms.craftengine.core.world.context.UseOnContext;
import net.momirealms.craftengine.proxy.bukkit.craftbukkit.event.CraftEventFactoryProxy;
import net.momirealms.craftengine.proxy.minecraft.world.level.BlockGetterProxy;
import org.bukkit.World;

import java.util.concurrent.ThreadLocalRandom;

/** Opt-in replacement for CE crop_block. Season and soil affect only natural age progression. */
public final class SeasonCropBehavior extends BukkitBlockBehavior implements BonemealableBlock, RandomTickBlock {
    private final CropBlockBehavior crop;
    private final SeasonGrowth growth;
    private final CropSeasons seasons;

    public static BlockBehaviorFactory<SeasonCropBehavior> factory(CropSeasons seasons) {
        return (block, section) -> {
            // CE reads these keys directly, outside FD's argument recorder.
            for (String key : new String[]{"grow-speed", "light-requirement", "max-light-requirement",
                    "spawn-light-requirement", "max-spawn-light-requirement", "is-bone-meal-target"}) {
                BehaviorArgRecorder.record(key);
            }
            BehaviorArgRecorder.recordSection("bone-meal-age-bonus");
            CropBlockBehavior crop = CropBlockBehavior.FACTORY.create(block, section);
            SeasonGrowth growth = SeasonGrowth.parse(section, crop.growSpeed);
            if (!growth.rates().isEmpty()) seasons.request();
            return new SeasonCropBehavior(crop, growth, seasons);
        };
    }

    private SeasonCropBehavior(CropBlockBehavior crop, SeasonGrowth growth, CropSeasons seasons) {
        super(crop.block());
        this.crop = crop;
        this.growth = growth;
        this.seasons = seasons;
    }

    public double growthRate(String season, Key soil) {
        return growth.withSoil(growth.rate(season), soil);
    }

    public boolean usesSoil() {
        return !growth.soilMultipliers().isEmpty();
    }

    public CropBlockBehavior crop() {
        return crop;
    }

    public static boolean usesCalendar(ImmutableBlockState state) {
        var behavior = state.behavior().getFirst(SeasonCropBehavior.class);
        return behavior != null && !behavior.growth.rates().isEmpty() && behavior.active(state);
    }

    // A pack can accidentally append this behavior to an existing crop_block via a template.
    // In that case CE already owns both ticks and bone meal, so this wrapper must stay passive.
    private boolean active(ImmutableBlockState state) {
        return state.behavior().getFirst(SeasonCropBehavior.class) == this
                && state.behavior().getFirst(CropBlockBehavior.class) == null;
    }

    @Override
    public boolean canRandomlyTick(ImmutableBlockState state) {
        return crop.canRandomlyTick(state);
    }

    @Override
    public void randomTick(Object block, Object[] args) {
        ImmutableBlockState state = BlockStateUtils.getOptionalCustomBlockState(args[0]).orElse(null);
        if (state == null || !active(state) || crop.isMaxAge(state)) return;
        World world = growth.rates().isEmpty() ? null : CraftEngineAdapter.toWorld(args[1]);
        double speed = growth.rate(world == null ? null : seasons.seasonOf(world));
        if (speed <= 0) return;
        int light = CropBlockBehavior.getRawBrightness(args[1], args[2]);
        if (light < crop.minGrowLight || light > crop.maxGrowLight) return;
        if (usesSoil()) {
            // The support shares the random tick's owned column. Never load a chunk for this lookup.
            Object below = BlockGetterProxy.INSTANCE.getBlockStateIfLoaded(args[1], LocationUtils.below(args[2]));
            ImmutableBlockState soil = BlockStateUtils.getNullableCustomBlockState(below);
            speed = growth.withSoil(speed, soil == null || soil.isEmpty() ? null : soil.owner().value().id());
            if (speed <= 0) return;
        }
        int before = crop.getAge(state);
        int after = SeasonGrowth.nextAge(before, crop.ageProperty.max, speed,
                speed == Math.floor(speed) ? 0 : ThreadLocalRandom.current().nextDouble());
        if (after > before) {
            var next = state.with(crop.ageProperty, after);
            CraftEventFactoryProxy.INSTANCE.handleBlockGrowEvent(args[1], args[2],
                    next.customBlockState().minecraftState(), UpdateFlags.UPDATE_CLIENTS);
        }
    }

    @Override
    public boolean canSurvive(Object block, Object[] args) {
        return !active(blockDefinition.defaultState()) || crop.canSurvive(block, args);
    }

    @Override
    public InteractionResult useOnBlock(UseOnContext context, ImmutableBlockState state) {
        return active(state) ? crop.useOnBlock(context, state) : InteractionResult.PASS;
    }

    @Override
    public boolean isValidBonemealTarget(Object block, Object[] args) {
        return BlockStateUtils.getOptionalCustomBlockState(args[2]).filter(this::active).isPresent()
                && crop.isValidBonemealTarget(block, args);
    }

    @Override
    public boolean isBonemealSuccess(Object block, Object[] args) {
        return active(blockDefinition.defaultState()) && crop.isBonemealSuccess(block, args);
    }

    @Override
    public void performBonemeal(Object block, Object[] args) {
        if (BlockStateUtils.getOptionalCustomBlockState(args[3]).filter(this::active).isPresent()) {
            crop.performBonemeal(block, args);
        }
    }
}
