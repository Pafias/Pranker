package me.pafias.pranker.utils;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.manager.server.ServerVersion;

/**
 * The plugin compiles against the newest API but runs on 1.17.1+, so anything newer than 1.17.1 has to be looked up
 * or guarded at runtime
 */
public final class Compat {

    private Compat() {
    }

    public static ServerVersion version() {
        return PacketEvents.getAPI().getServerManager().getVersion();
    }

    public static boolean atLeast(ServerVersion version) {
        return version().isNewerThanOrEquals(version);
    }

    /**
     * The first of the named static constants that exists on this server, for constants that got renamed between
     * versions (e.g. Particle.REDSTONE -> DUST). Works whether the holder is an enum or one of the newer registry
     * interfaces. Null if none of them exist
     */
    public static <T> T constant(Class<T> type, String... names) {
        for (String name : names) {
            try {
                final Object value = type.getField(name).get(null);
                if (type.isInstance(value))
                    return type.cast(value);
            } catch (NoSuchFieldException | IllegalAccessException ignored) {
            }
        }
        return null;
    }

}
