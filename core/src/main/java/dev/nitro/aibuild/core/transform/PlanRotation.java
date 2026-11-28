package dev.nitro.aibuild.core.transform;

import dev.nitro.aibuild.core.plan.Pos;

/**
 * Rotation about the Y axis, clockwise when viewed from above, matching
 * Minecraft's own {@code Rotation} enum so the two can be mapped one to one.
 */
public enum PlanRotation {
    NONE,
    CLOCKWISE_90,
    CLOCKWISE_180,
    COUNTERCLOCKWISE_90;

    /**
     * The rotation that turns the plan's front toward a player looking {@code facing}.
     *
     * <p>Plans are authored with their front on the north (-Z) side. The build
     * lands in front of the player, so for the front to face them it has to point
     * back the way they are looking: a player looking north sees the south side of
     * whatever is ahead of them, so plan north must end up south.
     *
     * <p>Before 0.4.0 this turned plan north to point the same way the player was
     * looking, which put the front (and the lever or door on it) on the far side.
     */
    public static PlanRotation toFace(Cardinal facing) {
        return switch (facing) {
            case NORTH -> CLOCKWISE_180;
            case EAST -> COUNTERCLOCKWISE_90;
            case SOUTH -> NONE;
            case WEST -> CLOCKWISE_90;
        };
    }

    /** The rotation that undoes this one. */
    public PlanRotation inverse() {
        return switch (this) {
            case NONE -> NONE;
            case CLOCKWISE_90 -> COUNTERCLOCKWISE_90;
            case CLOCKWISE_180 -> CLOCKWISE_180;
            case COUNTERCLOCKWISE_90 -> CLOCKWISE_90;
        };
    }

    /** Rotates a local offset. Y is untouched. */
    public Pos apply(Pos p) {
        return switch (this) {
            case NONE -> p;
            case CLOCKWISE_90 -> new Pos(-p.z(), p.y(), p.x());
            case CLOCKWISE_180 -> new Pos(-p.x(), p.y(), -p.z());
            case COUNTERCLOCKWISE_90 -> new Pos(p.z(), p.y(), -p.x());
        };
    }
}
