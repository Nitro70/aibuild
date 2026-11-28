package dev.nitro.aibuild.fabric.mcp;

import dev.nitro.aibuild.core.mcp.McpServer;
import dev.nitro.aibuild.core.plan.Placement;
import dev.nitro.aibuild.core.plan.Pos;
import dev.nitro.aibuild.core.scene.SceneGrid;
import dev.nitro.aibuild.core.transform.CoordinateTransform;
import dev.nitro.aibuild.fabric.world.Aim;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The world as the MCP tools see it, whichever way the game is being played.
 *
 * <p>Two implementations. {@link ServerWorldBackend} works on a server's own
 * world (singleplayer's integrated server, or a dedicated server) and writes
 * blocks directly. The client's backend works on a server without the mod, reading
 * the client's copy of the world and building with /setblock and /fill.
 *
 * <p>Every method is called from an HTTP worker thread and is responsible for
 * hopping onto the right game thread itself.
 */
public interface WorldBackend {

    /** One line on what kind of game this is and how blocks get placed. */
    String connection();

    /** @throws McpServer.ToolException when nobody is in the world */
    PlayerView player() throws Exception;

    /**
     * Reads a box of the world.
     *
     * @param dimension null for the player's own
     */
    SceneGrid capture(String dimension, CoordinateTransform frame, Pos min, Pos max) throws Exception;

    /** Places a build and waits for it to finish. */
    BuildOutcome build(BuildJob job) throws Exception;

    /** @return what was undone, for the agent to read */
    String undo() throws Exception;

    /** @return true if something was running and has been told to stop */
    boolean cancel() throws Exception;

    /** Runs a command as the player and returns what it printed. */
    List<String> runCommand(String command) throws Exception;

    /** What is being built right now, or "idle". */
    String activity();

    /** A picture of the game window, or a ToolException where there is no window. */
    Screenshot screenshot(int maxWidth) throws Exception;

    record Screenshot(byte[] bytes, String mimeType, int width, int height, String note) {}

    /**
     * @param aim      what the crosshair is on, or null
     * @param aimBlock the block there as a /setblock string, or null
     * @param paused   singleplayer is paused, so the world is frozen and the client
     *                 sees nothing new until the player returns
     */
    record PlayerView(String name, UUID id, String dimension, double x, double y, double z, Pos feet,
                      float yaw, float pitch, Aim.Target aim, String aimBlock, String gameMode,
                      long dayTime, boolean paused, Map<String, Pos> marks) {}

    /**
     * @param speed    blocks per step; 0 for everything at once
     * @param paced    one step per game tick, so the player can watch it go up;
     *                 otherwise steps follow each other as fast as the server allows
     * @param announce tell the player in chat when it finishes
     */
    record BuildJob(String name, List<Placement> placements, CoordinateTransform transform,
                    String dimension, int speed, boolean paced, boolean announce) {}

    /**
     * @param failed commands the server rejected, in commands mode. Always 0 when
     *               building directly.
     */
    record BuildOutcome(int planned, int placed, int skipped, int reshaped, int failed,
                        boolean cancelled, String note) {}
}
