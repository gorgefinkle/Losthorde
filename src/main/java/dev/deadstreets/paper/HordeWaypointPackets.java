package dev.deadstreets.paper;

import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.UUID;
import java.util.logging.Level;

/**
 * Sends Minecraft's native ClientboundTrackedWaypointPacket directly to players.
 *
 * Unlike waypoint_transmit_range, a position waypoint is not owned by a living
 * entity. Its UUID and Vec3i position are entirely server-defined, so it keeps
 * working when the horde is virtual and every chunk containing its members is
 * unloaded.
 *
 * Packet/NMS classes are resolved reflectively because this plugin otherwise
 * compiles against the stable Paper API only.
 */
final class HordeWaypointPackets {
    private static boolean initialized;
    private static boolean failed;
    private static boolean failureLogged;
    private static JavaPlugin plugin;
    private static Class<?> packetClass;
    private static Class<?> configClass;
    private static Class<?> vec3iClass;
    private static Constructor<?> vec3iConstructor;
    private static Object defaultConfig;
    private static Method trackPosition;
    private static Method updatePosition;
    private static Method removeWaypoint;

    private HordeWaypointPackets() {}

    static synchronized void initialize(JavaPlugin owner) {
        if (initialized) return;
        if (failed) throw new IllegalStateException("Native waypoint packet bridge previously failed");
        plugin = owner;
        try {
            packetClass = Class.forName("net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket");
            configClass = firstClass(
                    "net.minecraft.world.waypoint.Waypoint$Config",
                    "net.minecraft.world.waypoints.Waypoint$Icon");
            vec3iClass = Class.forName("net.minecraft.core.Vec3i");
            vec3iConstructor = vec3iClass.getConstructor(int.class, int.class, int.class);
            defaultConfig = makeDefaultConfig(configClass);
            trackPosition = findStatic(packetClass,
                    new String[]{"addWaypointPosition", "trackPos", "trackPosition"},
                    UUID.class, configClass, vec3iClass);
            updatePosition = findStatic(packetClass,
                    new String[]{"updateWaypointPosition", "updatePos", "updatePosition"},
                    UUID.class, configClass, vec3iClass);
            removeWaypoint = findStatic(packetClass,
                    new String[]{"removeWaypoint", "untrack"},
                    UUID.class);
            initialized = true;
            plugin.getLogger().info("Native horde locator packet bridge ready: position TRACK/UPDATE/UNTRACK supported.");
        } catch (ReflectiveOperationException | LinkageError ex) {
            failed = true;
            throw new IllegalStateException("Paper 26.2 native position-waypoint packet API is unavailable", ex);
        }
    }

    static boolean selfTest() {
        try {
            requireInitialized();
            UUID testId = UUID.nameUUIDFromBytes("deadstreets:locator-packet-smoke".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            Object track = trackPosition.invoke(null, testId, defaultConfig, vec3i(12, 64, -34));
            Object update = updatePosition.invoke(null, testId, defaultConfig, vec3i(13, 64, -34));
            Object untrack = removeWaypoint.invoke(null, testId);
            return packetClass.isInstance(track) && packetClass.isInstance(update) && packetClass.isInstance(untrack);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            logFailure("Native position-waypoint packet construction smoke test failed", ex);
            return false;
        }
    }

    static boolean track(Player player, UUID waypointId, int x, int y, int z) {
        return send(player, invokePosition(trackPosition, waypointId, x, y, z));
    }

    static boolean update(Player player, UUID waypointId, int x, int y, int z) {
        return send(player, invokePosition(updatePosition, waypointId, x, y, z));
    }

    static boolean untrack(Player player, UUID waypointId) {
        requireInitialized();
        try {
            return send(player, removeWaypoint.invoke(null, waypointId));
        } catch (ReflectiveOperationException | RuntimeException ex) {
            logFailure("Could not create or send horde waypoint removal packet", ex);
            return false;
        }
    }

    private static Object invokePosition(Method factory, UUID id, int x, int y, int z) {
        requireInitialized();
        try {
            return factory.invoke(null, id, defaultConfig, vec3i(x, y, z));
        } catch (ReflectiveOperationException | RuntimeException ex) {
            logFailure("Could not create native horde position waypoint packet", ex);
            return null;
        }
    }

    private static Object vec3i(int x, int y, int z) throws ReflectiveOperationException {
        return vec3iConstructor.newInstance(x, y, z);
    }

    private static boolean send(Player player, Object packet) {
        if (player == null || !player.isOnline() || packet == null) return false;
        try {
            Object handle = player.getClass().getMethod("getHandle").invoke(player);
            Object connection = getConnection(handle);
            if (connection == null) return false;
            Method send = findPacketSend(connection.getClass(), packet.getClass());
            send.invoke(connection, packet);
            return true;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            logFailure("Could not send a native horde waypoint packet to " + player.getName(), ex);
            return false;
        }
    }

    private static Object getConnection(Object handle) throws ReflectiveOperationException {
        for (Class<?> type = handle.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField("connection");
                field.setAccessible(true);
                return field.get(handle);
            } catch (NoSuchFieldException ignored) {
                // Continue through ServerPlayer's hierarchy.
            }
        }
        throw new NoSuchFieldException("ServerPlayer.connection");
    }

    private static Method findPacketSend(Class<?> connectionClass, Class<?> packetType)
            throws NoSuchMethodException {
        for (Class<?> type = connectionClass; type != null; type = type.getSuperclass()) {
            for (Method method : type.getDeclaredMethods()) {
                if (!method.getName().equals("send") || method.getParameterCount() != 1
                        || !method.getParameterTypes()[0].isAssignableFrom(packetType)) continue;
                method.setAccessible(true);
                return method;
            }
        }
        throw new NoSuchMethodException("ServerGamePacketListenerImpl.send(Packet)");
    }

    private static Class<?> firstClass(String... names) throws ClassNotFoundException {
        ClassNotFoundException last = null;
        for (String name : names) {
            try {
                return Class.forName(name);
            } catch (ClassNotFoundException ex) {
                last = ex;
            }
        }
        throw last == null ? new ClassNotFoundException("No waypoint config class candidates") : last;
    }

    private static Object makeDefaultConfig(Class<?> type) throws ReflectiveOperationException {
        for (String fieldName : new String[]{"NULL", "DEFAULT"}) {
            try {
                Field field = type.getField(fieldName);
                if (Modifier.isStatic(field.getModifiers()) && type.isAssignableFrom(field.getType())) {
                    return field.get(null);
                }
            } catch (NoSuchFieldException ignored) {
                // The public no-argument config constructor is the version-independent default.
            }
        }
        Constructor<?> constructor = type.getConstructor();
        return constructor.newInstance();
    }

    private static Method findStatic(Class<?> owner, String[] names, Class<?>... parameters)
            throws NoSuchMethodException {
        for (String name : names) {
            try {
                Method method = owner.getMethod(name, parameters);
                if (Modifier.isStatic(method.getModifiers())) return method;
            } catch (NoSuchMethodException ignored) {
                // Try the matching Yarn/runtime alias for this Minecraft build.
            }
        }
        throw new NoSuchMethodException(owner.getName() + "." + String.join("/", names));
    }

    private static void requireInitialized() {
        if (!initialized) throw new IllegalStateException("Native horde waypoint bridge has not been initialized");
    }

    private static synchronized void logFailure(String message, Throwable error) {
        if (plugin != null && !failureLogged) {
            failureLogged = true;
            plugin.getLogger().log(Level.SEVERE, message + "; horde locator dots are disabled.", error);
        }
    }
}
