package com.huidu.farmersdelight.util.compat;

import com.huidu.farmersdelight.api.util.WarningThrottle;
import net.momirealms.craftengine.bukkit.api.BukkitAdaptor;
import net.momirealms.craftengine.core.entity.player.Player;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Resolves one complete CE packet API per plugin class loader. Also used on CE's culling thread. */
public final class CraftEnginePackets {
    private static final AtomicBoolean DISABLED = new AtomicBoolean();
    private static final WarningThrottle WARNINGS = new WarningThrottle();
    private static volatile Logger logger = Logger.getLogger("FarmersDelight");
    private static final Bindings BINDINGS = resolve();
    private static final MethodHandle BEDROCK_EXTENSION = resolveBedrockExtension();

    private CraftEnginePackets() {}

    public static void initialize(Logger pluginLogger) {
        logger = pluginLogger;
        if (BINDINGS == null) disable(new NoSuchMethodError("Unsupported CraftEngine player packet API"));
    }

    public static boolean available() {
        return BINDINGS != null && !DISABLED.get();
    }

    // The extension translates the original menu. Only the gateway knows which packs were applied.
    public static boolean hasBedrockExtension(org.bukkit.entity.Player viewer) {
        if (viewer == null || BEDROCK_EXTENSION == null) return false;
        try {
            return bedrockExtension(BukkitAdaptor.adapt(viewer));
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    static boolean bedrockExtension(Player user) {
        if (user == null || BEDROCK_EXTENSION == null) return false;
        try {
            return (boolean) BEDROCK_EXTENSION.invokeExact(user);
        } catch (Throwable failure) {
            if (failure instanceof Error error && !(error instanceof LinkageError)) throw error;
            return false;
        }
    }

    private static MethodHandle resolveBedrockExtension() {
        try {
            return MethodHandles.publicLookup().findVirtual(Player.class, "hasBedrockExtension",
                    MethodType.methodType(boolean.class));
        } catch (ReflectiveOperationException | LinkageError | SecurityException unavailable) {
            return null;
        }
    }

    public static boolean send(Player player, Object packet) {
        if (!available()) return false;
        try {
            if (BINDINGS.legacy) BINDINGS.single.invokeExact(player, packet, false);
            else BINDINGS.single.invokeExact(player, packet);
            return true;
        } catch (Throwable failure) {
            return failed(failure);
        }
    }

    public static boolean sendBatch(Player player, List<?> packets) {
        if (!available()) return false;
        try {
            if (BINDINGS.legacy) {
                BINDINGS.batch.invokeExact(player, packets, false);
            } else if (BINDINGS.pair != null && packets.size() == 2) {
                BINDINGS.pair.invokeExact(player, packets.get(0), packets.get(1));
            } else if (BINDINGS.triple != null && packets.size() == 3) {
                BINDINGS.triple.invokeExact(player, packets.get(0), packets.get(1), packets.get(2));
            } else {
                BINDINGS.batch.invokeExact(player, packets.toArray());
            }
            return true;
        } catch (Throwable failure) {
            return failed(failure);
        }
    }

    private record Bindings(MethodHandle single, MethodHandle batch, MethodHandle pair,
                            MethodHandle triple, boolean legacy) {}

    private static Bindings resolve() {
        var lookup = MethodHandles.publicLookup();
        try {
            try {
                // The two-Object overload would treat a List and a boxed boolean as two packets.
                var single = lookup.findVirtual(Player.class, "sendPacket", MethodType.methodType(void.class, Object.class));
                var batch = lookup.findVirtual(Player.class, "sendPackets", MethodType.methodType(void.class, Object[].class));
                try {
                    var pair = lookup.findVirtual(Player.class, "sendPackets",
                            MethodType.methodType(void.class, Object.class, Object.class));
                    var triple = lookup.findVirtual(Player.class, "sendPackets",
                            MethodType.methodType(void.class, Object.class, Object.class, Object.class));
                    return new Bindings(single, batch, pair, triple, false);
                } catch (NoSuchMethodException | IllegalAccessException noFixedArity) {
                    return new Bindings(single, batch, null, null, false);
                }
            } catch (NoSuchMethodException legacy) {
                return new Bindings(
                        lookup.findVirtual(Player.class, "sendPacket", MethodType.methodType(void.class, Object.class, boolean.class)),
                        lookup.findVirtual(Player.class, "sendPackets", MethodType.methodType(void.class, List.class, boolean.class)),
                        null, null, true);
            }
        } catch (ReflectiveOperationException | LinkageError | SecurityException unavailable) {
            return null;
        }
    }

    private static boolean failed(Throwable failure) {
        if (failure instanceof LinkageError linkage) {
            disable(linkage);
        } else if (failure instanceof Error error) {
            throw error;
        } else if (WARNINGS.allow("craftengine", "packets")) {
            logger.log(Level.WARNING, "CraftEngine packet delivery failed", failure);
        }
        return false;
    }

    private static void disable(LinkageError failure) {
        if (DISABLED.compareAndSet(false, true)) {
            logger.log(Level.WARNING, "CraftEngine packet displays and recipe notifications disabled", failure);
        }
    }
}
