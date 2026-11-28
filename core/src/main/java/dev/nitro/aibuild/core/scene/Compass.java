package dev.nitro.aibuild.core.scene;

import dev.nitro.aibuild.core.plan.Pos;
import dev.nitro.aibuild.core.transform.PlanRotation;

/**
 * Relates a rotated plan frame back to the real compass.
 *
 * <p>The plan is turned so its front faces the player, which means the model's
 * "north" is not the world's north. Telling it which way is which lets a prompt
 * like "a bridge to the east" still mean east.
 */
public final class Compass {

    private Compass() {}

    public static String describe(PlanRotation rotation) {
        String front = name(rotation.apply(new Pos(0, 0, -1)));
        String right = name(rotation.apply(new Pos(1, 0, 0)));
        if (rotation == PlanRotation.NONE) {
            return "Your axes match the real compass: -Z is north, +X is east.";
        }
        return "Your axes are turned so the front faces the player. In the real world your -Z points "
                + front + ", +Z points " + opposite(front) + ", +X points " + right + " and -X points "
                + opposite(right) + ". If the request names a compass direction, use these.";
    }

    static String name(Pos unit) {
        if (unit.z() < 0) {
            return "north";
        }
        if (unit.z() > 0) {
            return "south";
        }
        return unit.x() > 0 ? "east" : "west";
    }

    private static String opposite(String direction) {
        return switch (direction) {
            case "north" -> "south";
            case "south" -> "north";
            case "east" -> "west";
            default -> "east";
        };
    }
}
