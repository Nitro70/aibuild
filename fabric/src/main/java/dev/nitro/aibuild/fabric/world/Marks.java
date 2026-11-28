package dev.nitro.aibuild.fabric.world;

import dev.nitro.aibuild.core.plan.Pos;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Named points a player saved with {@code /aibuild mark <name>}, so a prompt can
 * say "a wall from a to b" or "at gate, an archway".
 *
 * <p>Kept in memory per player and per dimension. One store for the whole game:
 * in singleplayer the client and the integrated server share the JVM, so both
 * see the same marks.
 */
public final class Marks {

    private record Saved(String dimension, Pos pos) {}

    private static final Map<UUID, Map<String, Saved>> BY_PLAYER = new ConcurrentHashMap<>();

    private Marks() {}

    public static void set(UUID player, String name, String dimension, Pos pos) {
        BY_PLAYER.computeIfAbsent(player, key -> Collections.synchronizedMap(new LinkedHashMap<>()))
                .put(name, new Saved(dimension, pos));
    }

    public static boolean remove(UUID player, String name) {
        Map<String, Saved> marks = BY_PLAYER.get(player);
        if (marks == null) {
            return false;
        }
        synchronized (marks) {
            return marks.keySet().removeIf(key -> key.equalsIgnoreCase(name));
        }
    }

    public static void clear(UUID player) {
        BY_PLAYER.remove(player);
    }

    /** Marks in one dimension, name to position, in the order they were made. */
    public static Map<String, Pos> in(UUID player, String dimension) {
        Map<String, Pos> out = new LinkedHashMap<>();
        Map<String, Saved> marks = BY_PLAYER.get(player);
        if (marks == null) {
            return out;
        }
        synchronized (marks) {
            for (Map.Entry<String, Saved> entry : marks.entrySet()) {
                if (entry.getValue().dimension().equals(dimension)) {
                    out.put(entry.getKey(), entry.getValue().pos());
                }
            }
        }
        return out;
    }

    /** Every mark, as "name at x,y,z (dimension)" lines, for listing. */
    public static Map<String, String> describeAll(UUID player) {
        Map<String, String> out = new LinkedHashMap<>();
        Map<String, Saved> marks = BY_PLAYER.get(player);
        if (marks == null) {
            return out;
        }
        synchronized (marks) {
            for (Map.Entry<String, Saved> entry : marks.entrySet()) {
                out.put(entry.getKey(), entry.getValue().pos() + " (" + entry.getValue().dimension() + ")");
            }
        }
        return out;
    }
}
