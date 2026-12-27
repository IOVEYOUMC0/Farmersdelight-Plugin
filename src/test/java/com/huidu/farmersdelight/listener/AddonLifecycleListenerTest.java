package com.huidu.farmersdelight.listener;

import com.huidu.farmersdelight.api.addon.FarmersDelightAddons;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.PluginEvent;
import org.bukkit.plugin.Plugin;
import sun.misc.Unsafe;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class AddonLifecycleListenerTest {

    @Test
    void disableWithdrawsTheDescriptionOfTheStoppedPlugin() throws ReflectiveOperationException {
        Plugin addon = plugin();
        FarmersDelightAddons.register(addon, 4, Set.of("compat-ce"));
        assertNotNull(FarmersDelightAddons.description(addon));

        new AddonLifecycleListener().onDisable(disableEvent(addon));

        assertNull(FarmersDelightAddons.description(addon));
    }

    private static PluginDisableEvent disableEvent(Plugin plugin) throws ReflectiveOperationException {
        Field unsafeField = Unsafe.class.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        PluginDisableEvent event = (PluginDisableEvent) ((Unsafe) unsafeField.get(null))
                .allocateInstance(PluginDisableEvent.class);
        Field pluginField = PluginEvent.class.getDeclaredField("plugin");
        pluginField.setAccessible(true);
        pluginField.set(event, plugin);
        return event;
    }

    private static Plugin plugin() {
        return (Plugin) Proxy.newProxyInstance(AddonLifecycleListenerTest.class.getClassLoader(),
                new Class<?>[]{Plugin.class}, (proxy, method, arguments) -> {
                    if (method.getReturnType() == boolean.class) return true;
                    if (method.getReturnType() == int.class) return 0;
                    if (method.getReturnType() == long.class) return 0L;
                    if (method.getName().equals("getName")) return "TestAddon";
                    if (method.getName().equals("getDescription")) return null;
                    return null;
                });
    }
}
