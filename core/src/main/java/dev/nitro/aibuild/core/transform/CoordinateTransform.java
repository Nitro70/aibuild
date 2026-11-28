package dev.nitro.aibuild.core.transform;

import dev.nitro.aibuild.core.plan.Pos;

/**
 * Maps a plan's local coordinates into the world.
 *
 * <p>The model only ever sees local coordinates with the origin at 0,0,0. Keeping
 * world coordinates out of the prompt means a plan is reusable anywhere, the model
 * has less to track, and rotation costs nothing.
 */
public record CoordinateTransform(Pos origin, PlanRotation rotation) {

    /** World coordinates as they are: no shift, no turn. */
    public static final CoordinateTransform IDENTITY =
            new CoordinateTransform(new Pos(0, 0, 0), PlanRotation.NONE);

    public static CoordinateTransform at(Pos origin) {
        return new CoordinateTransform(origin, PlanRotation.NONE);
    }

    public Pos toWorld(Pos local) {
        return rotation.apply(local).plus(origin);
    }

    /** The inverse of {@link #toWorld}: where a world position sits in plan coordinates. */
    public Pos toLocal(Pos world) {
        Pos shifted = new Pos(world.x() - origin.x(), world.y() - origin.y(), world.z() - origin.z());
        return rotation.inverse().apply(shifted);
    }
}
