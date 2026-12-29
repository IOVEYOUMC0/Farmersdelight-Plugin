package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.api.recipe.JumpTarget;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PlanningLifecycleTest {
    private static final JumpTarget RECIPE = new JumpTarget("example:station", "example:noodles");

    @Test
    void anUnavailableManualRouteStopsTrackingWhileAnExhaustedBudgetCanRetry() {
        var selected = new PlanningGoal.Choice(RECIPE, "example:meal");
        assertThrows(IllegalStateException.class, () -> PlanCapture.unavailable(selected, -1, false, false));
        assertThrows(ArithmeticException.class, () -> PlanCapture.unavailable(selected, -1, false, true));
        assertTrue(PlanCapture.unavailable(selected, -1, true, false));
        assertFalse(PlanCapture.unavailable(selected, 0, false, false));
        assertFalse(PlanCapture.unavailable(null, -1, false, false));
        assertFalse(PlanCapture.unavailable(PlanningGoal.Choice.CLOSED, -1, false, false));
    }

    @Test
    void delayedRestoreRejectsClearReplacementAndASecondReload() {
        var goal = new PlanningGoal(RECIPE, 4);
        var before = PlanningSettings.read(new YamlConfiguration());
        var after = PlanningSettings.read(new YamlConfiguration());
        var old = new RecipeTracking.State(goal, before);
        assertTrue(RecipeTracking.sameSession(after, old, after, old));
        assertFalse(RecipeTracking.sameSession(after, old, after, null), "cleared while discovery loaded");
        assertFalse(RecipeTracking.sameSession(after, old, after, new RecipeTracking.State(goal, after)),
                "restarted with the same target");
        assertFalse(RecipeTracking.sameSession(after, old, before, old), "config identity changed");
        assertTrue(RecipeTracking.sameSession(after, null, after, null), "saved goal on join");
        assertFalse(RecipeTracking.sameSession(after, null, after, old), "manual goal while waiting for saved goal");
    }

    @Test
    void delayedGuiReplyRequiresSamePlayerMenuConfigAndRecipeGeneration() {
        var owner = UUID.randomUUID();
        var menu = new Object();
        var settings = PlanningSettings.read(new YamlConfiguration());
        var session = new PlanMenu.Session(owner, 3L, settings);
        assertTrue(session.accepts(owner, menu, menu, 3L, settings));
        assertFalse(session.accepts(owner, menu, null, 3L, settings), "closed");
        assertFalse(session.accepts(owner, menu, new Object(), 3L, settings), "reopened");
        assertFalse(session.accepts(UUID.randomUUID(), menu, menu, 3L, settings), "different viewer");
        assertFalse(session.accepts(owner, menu, menu, 4L, settings), "recipe reload");
        assertFalse(session.accepts(owner, menu, menu, 3L, PlanningSettings.read(new YamlConfiguration())),
                "config reloaded to identical values");
    }

    @Test
    void legacyConfigIsSilentAndIndependentSwitchesAreBounded() {
        var config = new YamlConfiguration();
        assertEquals(PlanningSettings.OFF, PlanningSettings.read(config));
        config.set("recipe-tracking.enabled", true);
        config.set("recipe-tracking.debounce-ticks", -10);
        config.set("recipe-tracking.refresh-ticks", 1);
        config.set("recipe-tracking.max-amount", Integer.MAX_VALUE);
        config.set("recipe-tracking.display", "chat");
        var tracking = PlanningSettings.read(config);
        assertTrue(tracking.tracking());
        assertFalse(tracking.planning());
        assertEquals(PlanningSettings.Display.CHAT, tracking.display());
        assertEquals(1, tracking.debounce());
        assertEquals(20, tracking.refresh());
        assertEquals(256, tracking.maxAmount());
        config.set("recipe-tracking.enabled", false);
        config.set("recipe-planner.enabled", true);
        config.set("recipe-tracking.display", "invalid");
        config.set("recipe-planner.max-depth", 800);
        config.set("recipe-planner.max-nodes", -1);
        config.set("recipe-planner.budget-millis", -1);
        var planner = PlanningSettings.read(config);
        assertTrue(planner.planning());
        assertFalse(planner.tracking());
        assertEquals(PlanningSettings.Display.GUI_ONLY, planner.display());
        assertEquals(12, planner.depth());
        assertEquals(16, planner.nodes());
        assertEquals(1, planner.millis());
    }

    @Test
    void savedIdAndManualRoutesRoundTripWithoutStacksOrLiveCallbacks() {
        var target = new PlanningGoal(RECIPE, 16, true, Map.of(
                UUID.randomUUID(), new PlanningGoal.Choice(new JumpTarget("example:mill", "flour"), "example:flour"),
                UUID.randomUUID(), PlanningGoal.Choice.CLOSED));
        assertEquals(target, PlanningGoal.decode(target.encode(), 64));
        assertEquals(16, target.amount());
        assertEquals(32, target.amount(32).amount());
        assertNull(PlanningGoal.decode(target.encode(), 8));
        assertNull(PlanningGoal.decode(List.of("example:station", "run /op", "1", "false"), 64));
        assertNull(PlanningGoal.decode(List.of("example:station", "food", "-2", "false"), 64));
        assertNull(PlanningGoal.decode(List.of("example:station", "food", "1", "garbage"), 64));
        assertNull(PlanningGoal.decode(List.of("example:station", "food", "0001", "true"), 64));
        assertNull(PlanningGoal.decode(List.of("example:station", "food", "1", "false", "bad"), 64));
        assertNull(PlanningGoal.decode(List.of("example:station", "food", "1", "false", "bad", "", "", ""), 64));
        String id = UUID.randomUUID().toString();
        assertNull(PlanningGoal.decode(List.of("example:station", "food", "1", "false",
                id, "", "", "", id, "", "", ""), 64));
    }

    @Test
    void routeHistoryDoesNotGrowWithoutBound() {
        var goal = new PlanningGoal(RECIPE, 1);
        for (int i = 0; i < PlanningGoal.MAX_CHOICES; i++) {
            goal = goal.choose(new UUID(0, i), PlanningGoal.Choice.CLOSED);
            assertNotNull(goal);
        }
        assertNull(goal.choose(UUID.randomUUID(), PlanningGoal.Choice.CLOSED));
        assertNotNull(goal.choose(new UUID(0, 0), null).choose(UUID.randomUUID(), PlanningGoal.Choice.CLOSED));
    }

    @Test
    void placeholderValuesUseOnlyImmutableProgress() {
        var snapshot = new RecipeTracking.Summary("soup", 8, 7, 12, 58, false, 3);
        assertEquals("true", RecipeTracking.Summary.value(snapshot, "tracking_active"));
        assertEquals("soup", RecipeTracking.Summary.value(snapshot, "tracking_recipe"));
        assertEquals("8", RecipeTracking.Summary.value(snapshot, "tracking_amount"));
        assertEquals("58", RecipeTracking.Summary.value(snapshot, "tracking_progress"));
        assertEquals("5", RecipeTracking.Summary.value(snapshot, "tracking_missing"));
        assertEquals("false", RecipeTracking.Summary.value(snapshot, "tracking_ready"));
        assertEquals("false", RecipeTracking.Summary.value(null, "tracking_active"));
        assertEquals("", RecipeTracking.Summary.value(null, "tracking_recipe"));
        assertEquals("", new RecipePlanning(null).placeholder(UUID.randomUUID(), "tracking_active"));
    }
}
