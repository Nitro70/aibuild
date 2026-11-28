package dev.nitro.aibuild.fabric.world;

import dev.nitro.aibuild.core.plan.Pos;
import dev.nitro.aibuild.core.scene.SceneGrid;
import dev.nitro.aibuild.core.transform.CoordinateTransform;
import dev.nitro.aibuild.core.transform.PlanRotation;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Reads a box of the world into a {@link SceneGrid}.
 *
 * <p>Works on any {@link Level}, so the same code reads the server's world for a
 * direct build and the client's copy for a commands mode build. Must run on that
 * level's own thread.
 *
 * <p>The box is given in the frame's coordinates. For a model prompt that is the
 * plan's local frame, so the model sees the world exactly as it will build into
 * it, including block facings turned back by the plan's rotation. For an agent it
 * is the identity frame, which is just world coordinates.
 */
public final class SceneCapture {

    private SceneCapture() {}

    /**
     * Unloaded chunks come back as null rather than being loaded, so reading an
     * area never makes the server generate terrain.
     */
    public static SceneGrid capture(Level level, CoordinateTransform frame, Pos min, Pos max) {
        PlanRotation back = frame.rotation().inverse();
        Rotation turn = BlockResolver.toMinecraft(back);
        Map<BlockState, String> names = new IdentityHashMap<>();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        return SceneGrid.between(min, max).fill((x, y, z) -> {
            Pos world = frame.toWorld(new Pos(x, y, z));
            cursor.set(world.x(), world.y(), world.z());
            if (!level.isInWorldBounds(cursor)) {
                return "minecraft:void_air";
            }
            if (!level.isLoaded(cursor)) {
                return null;
            }
            BlockState state = level.getBlockState(cursor);
            if (turn != Rotation.NONE) {
                state = state.rotate(turn);
            }
            return names.computeIfAbsent(state, BlockStates::toCommandString);
        });
    }

    /** The dimension id, e.g. {@code minecraft:overworld}. */
    public static String dimensionOf(Level level) {
        return level.dimension().identifier().toString();
    }
}
