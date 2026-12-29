package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.api.block.CropSnapshot;
import com.huidu.farmersdelight.recipe.CuttingBoardRecipe;
import com.huidu.farmersdelight.recipe.CuttingBoardRecipe.ToolRequirement;
import com.huidu.farmersdelight.util.SoilRuleSupport;
import net.momirealms.craftengine.core.util.Key;
import org.bukkit.Location;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class StationInspectionTest {
    @Test
    void aRayChecksOwnershipBeforeReadingEvenTheFirstBlockOfTheNextChunk() {
        var eye = new Location(null, 0.5, 64, -1.5, 0, 0);
        var visited = new ArrayList<Integer>();
        assertNull(StationInspection.target(eye, 5, cell -> cell.getBlockZ() < 0, cell -> {
            visited.add(cell.getBlockZ());
            return true;
        }));
        assertEquals(List.of(-2, -1), visited);
        assertEquals(-1.5, eye.getZ());
        assertNull(StationInspection.target(eye, 5, cell -> false, cell -> fail("unexpected block read")));
    }

    @Test
    void aThinObstructionAtAnObliqueCornerHidesTheStationBehindIt() {
        // Moving equally along x and z crosses x=1 just before z=1. The interval is below 0.05 blocks.
        var eye = new Location(null, 0.51, 65.0, 0.5, -45, 0);
        var target = StationInspection.target(eye, 5, cell -> true, cell -> cell.getBlockX() < 1);
        assertNotNull(target);
        assertEquals(1, target.getBlockX());
        assertEquals(0, target.getBlockZ());
    }

    @Test
    void interactionAndRayBothIncludeTheNearFaceAtExactlyTheConfiguredDistance() {
        var eye = new Location(null, -1.5, 64.4, -2, 0, 0);
        var target = StationInspection.target(eye, 5, cell -> true, cell -> cell.getBlockZ() != 3);
        assertNotNull(target);
        assertTrue(StationInspection.withinReach(eye, -2, 64, 3, 5));
        assertFalse(StationInspection.withinReach(eye, -2, 65, 3, 5));
        assertNull(StationInspection.target(eye, 5, cell -> true, cell -> cell.getBlockZ() != 4));
        assertNull(StationInspection.target(new Location(null, 2.5, 64.3, 0.5, 0, 90), 5,
                cell -> cell.getBlockY() >= 64, cell -> true));
    }

    @Test
    void toolExamplesCannotExposeLockedRecipesOrBroadenRestrictedTags() {
        var knife = new ToolRequirement(Key.of("example:knife"));
        var tag = new ToolRequirement(Key.of("example:axes"), true);
        var restricted = new ToolRequirement(Key.of("example:special"), true, Set.of(knife.key()), Set.of());
        var locked = board("secret", new ToolRequirement(Key.of("example:secret")));
        var visible = board("open", knife, tag, restricted, knife);
        assertEquals("example:knife, #example:axes", StationInspection.toolExamples(
                List.of(locked, visible), recipe -> recipe == visible));
        var inspected = new AtomicInteger();
        assertEquals("", StationInspection.toolExamples(Collections.nCopies(2_000, locked), recipe -> {
            inspected.incrementAndGet();
            return false;
        }));
        assertEquals(32, inspected.get());
    }

    private static CuttingBoardRecipe board(String id, ToolRequirement... tools) {
        return new CuttingBoardRecipe(id, null, null, List.of(tools), List.of(), null, 0);
    }

    @Test
    void unrelatedPlantsCannotSupplyAMatureHeadForTheSelectedStalk() {
        var lower = new CropSnapshot("test:tall", 4, 4, null, true, false, false);
        var ripe = new CropSnapshot("test:tall", 3, 3, null, true, false, true);
        assertTrue(CropInspection.samePlant(lower, ripe));
        assertFalse(CropInspection.samePlant(lower, null));
        assertFalse(CropInspection.samePlant(lower, new CropSnapshot("test:other", 3, 3, null, true, false, true)));
        assertFalse(CropInspection.samePlant(lower, new CropSnapshot("test:tall", 3, 3, null, false, false, true)));
    }

    @Test
    void vineBoneMealAndFloatGrowthRatesFollowTheActualBehaviors() {
        assertEquals("bone_vine", CropInspection.boneKey(true, false));
        assertEquals("bone_vine", CropInspection.boneKey(true, true));
        assertEquals("no_bone", CropInspection.boneKey(false, false));
        assertEquals("bone", CropInspection.boneKey(false, true));
        assertEquals("0.15", CropInspection.rate(0.15f));
        assertEquals("0.000001", CropInspection.rate(0.000001));
    }

    @Test
    void soilExamplesPreserveTagsAndExcludeStateSpecificExpressions() {
        var rules = new SoilRuleSupport.SoilRules(Set.of(), Set.of(Key.of("minecraft:dirt")),
                Set.of("sample:soil"), List.of(), Set.of("sample:wet_soil[wet=true]"));
        assertEquals("#minecraft:dirt, sample:soil", CropInspection.soilExamples(rules));
        assertEquals("", CropInspection.soilExamples(null));
    }
}
