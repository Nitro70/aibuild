package dev.nitro.aibuild.fabric.world;

import dev.nitro.aibuild.core.plan.Pos;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

/**
 * What a player's crosshair is on, out to any distance rather than just reach.
 *
 * <p>Uses the entity's own look direction, which the server keeps in step with the
 * client, so the server side gets the same answer the player sees.
 */
public final class Aim {

    /**
     * @param block  the block the crosshair is on
     * @param face   which face of it, e.g. "up"
     * @param origin the empty block in front of that face, which is where a build
     *               pointed at that spot starts
     */
    public record Target(Pos block, String face, Pos origin, double distance) {}

    private Aim() {}

    /** @return null when nothing is in range, or the crosshair is on open sky */
    public static Target lookTarget(Entity entity, double range) {
        // Fluids count, so pointing at a lake gives its surface rather than its bed.
        HitResult hit = entity.pick(range, 1.0f, true);
        if (hit.getType() != HitResult.Type.BLOCK || !(hit instanceof BlockHitResult blockHit)) {
            return null;
        }
        BlockPos pos = blockHit.getBlockPos();
        BlockPos front = pos.relative(blockHit.getDirection());
        double distance = entity.getEyePosition().distanceTo(hit.getLocation());
        return new Target(new Pos(pos.getX(), pos.getY(), pos.getZ()),
                blockHit.getDirection().getSerializedName(),
                new Pos(front.getX(), front.getY(), front.getZ()), distance);
    }

    public static Pos feet(Entity entity) {
        BlockPos pos = entity.blockPosition();
        return new Pos(pos.getX(), pos.getY(), pos.getZ());
    }
}
