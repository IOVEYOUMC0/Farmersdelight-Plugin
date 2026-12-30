package com.huidu.farmersdelight.gui;

import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Keeps the no-op editor tick registrations and the quit cleanup from regressing. */
class GuiTickLifecycleTest {

    @Test
    void onlyGuisWithTickWorkRegisterCallbacks() throws IOException {
        String base = read("src/main/java/com/huidu/farmersdelight/gui/AbstractInventoryGui.java");
        assertTrue(base.contains("protected boolean needsTick()"));
        assertTrue(base.contains("if (needsTick())"), "the callback registration has to be conditional");

        for (String editor : List.of("ChoiceBuilderGui", "ConfirmGui", "CookingPotEditorGui",
                "CuttingBoardEditorGui", "TagPickerGui")) {
            String source = read("src/main/java/com/huidu/farmersdelight/gui/editor/" + editor + ".java");
            assertTrue(source.contains("protected boolean needsTick()"), editor + " should opt out");
            assertTrue(source.contains("return false;"), editor + " has no tick work");
        }
        for (String ticking : List.of("CookingPotGui", "RecipeViewGui")) {
            String source = read("src/main/java/com/huidu/farmersdelight/gui/" + ticking + ".java");
            assertFalse(source.contains("boolean needsTick()"), ticking + " overrides onTick and must keep ticking");
        }
    }

    @Test
    void editorQuitRemovesTheTickCallbackAndGuiTickManagerSupportsIt() throws IOException {
        String manager = read("src/main/java/com/huidu/farmersdelight/gui/GuiTickManager.java");
        assertTrue(manager.contains("public synchronized void unregisterPlayer(Player player)"));
        assertTrue(manager.contains("playerTickCallbacks.entrySet().removeIf"),
                "the quit cleanup must remove every callback of that player");

        String listener = read("src/main/java/com/huidu/farmersdelight/gui/editor/RecipeEditorListener.java");
        int quit = listener.indexOf("public void onQuit(PlayerQuitEvent event)");
        assertTrue(quit > 0);
        assertTrue(listener.indexOf("unregisterPlayer(event.getPlayer())", quit) > quit,
                "a quit without a close event must still release the editor tick callback");
    }

    @AfterEach
    void clearTickManager() {
        GuiTickManager.cleanup();
    }

    @Test
    void cancelledOpenKeepsTheExistingViewAndAddsNoTickCallback() {
        var viewer = new Viewer();
        var previous = new TestGui(viewer, false);
        var denied = new TestGui(viewer, true);
        viewer.open = inventory -> viewer.current = view(inventory);
        previous.doOpen(null);
        viewer.open = inventory -> null;

        denied.doOpen(null);

        assertSame(previous, viewer.active);
        assertFalse(previous.closed);
        assertTrue(denied.closed);
        assertEquals(0, GuiTickManager.getInstance(null).getActiveCallbackCount());
    }

    @Test
    void programmaticCloseDetachesTheSessionEvenWithoutACloseEvent() {
        var viewer = new Viewer();
        var gui = new TestGui(viewer, false);
        viewer.open = inventory -> viewer.current = view(inventory);
        gui.doOpen(null);
        assertSame(gui, viewer.active);
        gui.close();
        assertNull(viewer.active);
        var replacement = new TestGui(viewer, false);
        replacement.doOpen(null);
        gui.close();
        assertSame(replacement, viewer.active);
    }

    @Test
    void aCancelledPageChangeRetiresOnlyItsOwnSession() {
        var viewer = new Viewer();
        var gui = new TestGui(viewer, false);
        viewer.open = inventory -> viewer.current = view(inventory);
        gui.doOpen(null);
        viewer.open = inventory -> null;
        gui.doOpen(null);
        assertTrue(gui.closed);
        assertNull(viewer.active);
    }

    @Test
    void replacedViewDoesNotPublishTheAttemptedGui() {
        var viewer = new Viewer();
        var attempted = new TestGui(viewer, true);
        var replacement = new TestGui(viewer, false);
        viewer.open = inventory -> {
            viewer.current = view(replacement.inventory);
            return view(inventory);
        };

        attempted.doOpen(null);

        assertSame(replacement.inventory, viewer.current.getTopInventory());
        assertTrue(attempted.closed);
        assertNull(viewer.active);
        assertEquals(0, GuiTickManager.getInstance(null).getActiveCallbackCount());
    }

    private static InventoryView view(Inventory top) {
        return proxy(InventoryView.class, (obj, method, args) -> {
            if (method.getName().equals("getTopInventory")) return top;
            throw new AssertionError(method.getName());
        });
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    private static final class Viewer {
        final UUID id = UUID.randomUUID();
        InventoryView current;
        TestGui active;
        Function<Inventory, InventoryView> open;
        final Player player = proxy(Player.class, (obj, method, args) -> switch (method.getName()) {
            case "getUniqueId" -> id;
            case "getOpenInventory" -> current;
            case "openInventory" -> open.apply((Inventory) args[0]);
            default -> throw new AssertionError(method.getName());
        });
    }

    private static final class TestGui extends AbstractInventoryGui {
        private final Viewer viewer;
        private final boolean ticking;

        TestGui(Viewer viewer, boolean ticking) {
            super(null, viewer.player);
            this.viewer = viewer;
            this.ticking = ticking;
            this.inventory = proxy(Inventory.class, (obj, method, args) -> {
                throw new AssertionError(method.getName());
            });
        }

        @Override protected boolean needsTick() { return ticking; }
        @Override protected AbstractInventoryGui findExistingGui(UUID id) { return viewer.active; }
        @Override protected void putActiveGui(UUID id, AbstractInventoryGui gui) { viewer.active = (TestGui) gui; }
        @Override protected void removeFromActiveGuis(UUID id) { if (viewer.active == this) viewer.active = null; }
        @Override protected void ensureListenerRegistered() {}
    }

    private static String read(String relative) throws IOException {
        for (String prefix : new String[]{"", "FarmersDelight/"}) {
            Path path = Path.of(prefix + relative);
            if (Files.isRegularFile(path)) return Files.readString(path);
        }
        throw new IOException("source not found: " + relative);
    }
}
