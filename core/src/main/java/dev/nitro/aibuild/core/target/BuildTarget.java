package dev.nitro.aibuild.core.target;

import dev.nitro.aibuild.core.plan.Pos;
import dev.nitro.aibuild.core.transform.Cardinal;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Where a build should go, read off the front of a prompt.
 *
 * <ul>
 *   <li>{@code a stone tower}: where the player is looking, or just in front of them</li>
 *   <li>{@code at 120 64 -30 a stone tower}: those coordinates, {@code ~} for relative</li>
 *   <li>{@code at gate a stone tower}: a mark the player saved with {@code /aibuild mark gate}</li>
 *   <li>{@code at me a stone tower}: where the player is standing</li>
 * </ul>
 *
 * <p>Parsed here rather than as Brigadier arguments so the server and the client
 * read a prompt identically, and so "at the beach, a hut" still works as a prompt:
 * anything after {@code at} that is not coordinates or a known mark is left alone.
 */
public final class BuildTarget {

    /** Mark names: short, no spaces, so they cannot be confused with a prompt. */
    public static final Pattern MARK_NAME = Pattern.compile("[A-Za-z0-9_-]{1,24}");

    public enum Kind { LOOK, COORDS, MARK, FEET }

    /** One coordinate, absolute or relative to the player's feet. */
    public record Coord(int value, boolean relative) {
        int resolve(int base) {
            return relative ? base + value : value;
        }

        @Override
        public String toString() {
            return relative ? (value == 0 ? "~" : "~" + value) : Integer.toString(value);
        }
    }

    /**
     * @param prompt what is left to build once the location is taken off the front
     */
    public record Parsed(Kind kind, Coord x, Coord y, Coord z, String mark, String prompt) {}

    /**
     * Where the build ends up.
     *
     * @param origin the plan's 0,0,0 in the world
     * @param facing which way the player looks, for turning the front toward them
     * @param where  a short description for chat, e.g. "where you are looking (12, 64, -3)"
     */
    public record Resolved(Pos origin, Cardinal facing, String where) {}

    private BuildTarget() {}

    public static Parsed parse(String prompt, Map<String, Pos> marks) {
        String text = prompt == null ? "" : prompt.strip();
        if (!text.toLowerCase(Locale.ROOT).startsWith("at ")) {
            return new Parsed(Kind.LOOK, null, null, null, null, text);
        }

        String rest = text.substring(3).stripLeading();
        String[] tokens = rest.split("\\s+", 5);

        if (tokens.length >= 4) {
            Optional<Coord> x = coord(tokens[0]);
            Optional<Coord> y = coord(tokens[1]);
            Optional<Coord> z = coord(tokens[2]);
            if (x.isPresent() && y.isPresent() && z.isPresent()) {
                String remaining = rest.split("\\s+", 4)[3].strip();
                return new Parsed(Kind.COORDS, x.get(), y.get(), z.get(), null, stripComma(remaining));
            }
        }

        if (tokens.length >= 2) {
            String word = stripComma(tokens[0]);
            String remaining = rest.split("\\s+", 2)[1].strip();
            if (word.equalsIgnoreCase("me") || word.equalsIgnoreCase("feet")) {
                return new Parsed(Kind.FEET, null, null, null, null, stripComma(remaining));
            }
            String mark = findMark(word, marks);
            if (mark != null) {
                return new Parsed(Kind.MARK, null, null, null, mark, stripComma(remaining));
            }
        }

        // "at the beach, a hut": not a location we understand, so it is all prompt.
        return new Parsed(Kind.LOOK, null, null, null, null, text);
    }

    /**
     * @param feet          the block the player is standing in
     * @param yaw           the player's yaw, for the facing
     * @param lookingAt     the empty block in front of whatever the crosshair is on,
     *                      or null when it is not on anything in range
     * @param useLook       whether a plain prompt builds where the player looks
     * @param inFrontOffset how far in front of the player a build goes otherwise
     */
    public static Resolved resolve(Parsed parsed, Pos feet, float yaw, Pos lookingAt,
                                   Map<String, Pos> marks, boolean useLook, int inFrontOffset) {
        Cardinal facing = Cardinal.fromYaw(yaw);
        return switch (parsed.kind()) {
            case COORDS -> {
                Pos origin = new Pos(parsed.x().resolve(feet.x()), parsed.y().resolve(feet.y()),
                        parsed.z().resolve(feet.z()));
                yield new Resolved(origin, facing, "at " + origin);
            }
            case MARK -> {
                Pos origin = marks.get(parsed.mark());
                yield new Resolved(origin, facing, "at mark '" + parsed.mark() + "' (" + origin + ")");
            }
            case FEET -> new Resolved(feet, facing, "where you stand (" + feet + ")");
            case LOOK -> {
                if (useLook && lookingAt != null) {
                    yield new Resolved(lookingAt, facing, "where you are looking (" + lookingAt + ")");
                }
                Pos origin = inFront(feet, facing, inFrontOffset);
                yield new Resolved(origin, facing, inFrontOffset + " blocks in front of you (" + origin + ")");
            }
        };
    }

    public static Pos inFront(Pos feet, Cardinal facing, int distance) {
        return switch (facing) {
            case NORTH -> new Pos(feet.x(), feet.y(), feet.z() - distance);
            case SOUTH -> new Pos(feet.x(), feet.y(), feet.z() + distance);
            case EAST -> new Pos(feet.x() + distance, feet.y(), feet.z());
            case WEST -> new Pos(feet.x() - distance, feet.y(), feet.z());
        };
    }

    private static String findMark(String word, Map<String, Pos> marks) {
        if (marks == null) {
            return null;
        }
        for (String name : marks.keySet()) {
            if (name.equalsIgnoreCase(word)) {
                return name;
            }
        }
        return null;
    }

    static Optional<Coord> coord(String token) {
        String text = stripComma(token);
        try {
            if (text.startsWith("~")) {
                String offset = text.substring(1);
                return Optional.of(new Coord(offset.isEmpty() ? 0 : Integer.parseInt(offset), true));
            }
            // Decimals are accepted and floored, since players copy them from F3.
            if (text.contains(".")) {
                return Optional.of(new Coord((int) Math.floor(Double.parseDouble(text)), false));
            }
            return Optional.of(new Coord(Integer.parseInt(text), false));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static String stripComma(String text) {
        String out = text.strip();
        while (out.endsWith(",") || out.endsWith(":")) {
            out = out.substring(0, out.length() - 1).strip();
        }
        while (out.startsWith(",") || out.startsWith(":")) {
            out = out.substring(1).strip();
        }
        return out;
    }
}
