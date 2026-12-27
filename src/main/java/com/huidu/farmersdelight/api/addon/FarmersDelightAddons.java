package com.huidu.farmersdelight.api.addon;

import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Descriptions used by the FarmersDelight version command. */
public final class FarmersDelightAddons {
    private static final Map<Plugin, AddonDescription> DESCRIPTIONS = new IdentityHashMap<>();

    private FarmersDelightAddons() {}

    /** Registers or replaces the calling addon's description. FD removes it when the addon disables. */
    public static void register(Plugin owner, int minimumApiRevision, Set<String> requiredFeatures) {
        register(owner, new AddonDescription(minimumApiRevision, requiredFeatures));
    }

    public static synchronized void register(Plugin owner, AddonDescription description) {
        if (owner.isEnabled()) {
            DESCRIPTIONS.put(owner, Objects.requireNonNull(description));
        }
    }

    public static synchronized void unregister(Plugin owner) {
        DESCRIPTIONS.remove(owner);
    }

    @ApiStatus.Internal
    public static synchronized void clear() {
        DESCRIPTIONS.clear();
    }

    @Nullable
    public static synchronized AddonDescription description(Plugin owner) {
        return DESCRIPTIONS.get(owner);
    }
}
