package dev.nitro.aibuild.fabric.client.mcp;

import dev.nitro.aibuild.core.mcp.McpServer.ToolException;
import dev.nitro.aibuild.core.plan.Pos;
import dev.nitro.aibuild.core.scene.SceneGrid;
import dev.nitro.aibuild.core.transform.CoordinateTransform;
import dev.nitro.aibuild.fabric.AiBuildMod;
import dev.nitro.aibuild.fabric.mcp.McpHost;
import dev.nitro.aibuild.fabric.mcp.ServerWorldBackend;
import dev.nitro.aibuild.fabric.mcp.WorldBackend;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;

import java.util.List;

/**
 * Runs the MCP server from the game client, so it is there whenever the game is
 * open, and points each tool call at whatever the player is in at that moment:
 * a singleplayer world (read and written directly on the integrated server), a
 * multiplayer server without the mod (commands), or nothing yet.
 */
public final class ClientMcp {

    private ClientMcp() {}

    public static void register() {
        RecentChat.register();
        apply();
        AiBuildMod.onReload(ClientMcp::apply);
        // The HTTP server's dispatcher is not a daemon thread, so it must be shut
        // down or it would keep the game's process alive after the window closes.
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> McpHost.stop());
    }

    private static void apply() {
        String note = McpHost.apply(AiBuildMod.config(), ClientMcp::current);
        if (note != null) {
            AiBuildMod.LOGGER.info(note);
        }
    }

    static WorldBackend current() {
        Minecraft client = Minecraft.getInstance();
        IntegratedServer singleplayer = client.getSingleplayerServer();
        if (singleplayer != null && client.player != null) {
            String name = singleplayer.getWorldData().getLevelName();
            return new ServerWorldBackend(singleplayer, () -> {
                var player = client.player;
                return player == null ? null : player.getUUID();
            }, "Singleplayer world \"" + name + "\"" + (singleplayer.isPublished() ? " (open to LAN)" : ""),
                    ClientScreenshot::take);
        }
        if (client.getConnection() != null && client.level != null) {
            return new ClientWorldBackend(client);
        }
        return NOT_IN_A_WORLD;
    }

    private static final WorldBackend NOT_IN_A_WORLD = new WorldBackend() {
        private ToolException none() {
            return new ToolException("Minecraft is open but not in a world yet. Ask the player to load a world "
                    + "or join a server, then try again.");
        }

        @Override
        public String connection() {
            return "not in a world";
        }

        @Override
        public PlayerView player() throws Exception {
            throw none();
        }

        @Override
        public SceneGrid capture(String dimension, CoordinateTransform frame, Pos min, Pos max) throws Exception {
            throw none();
        }

        @Override
        public BuildOutcome build(BuildJob job) throws Exception {
            throw none();
        }

        @Override
        public String undo() throws Exception {
            throw none();
        }

        @Override
        public boolean cancel() {
            return false;
        }

        @Override
        public List<String> runCommand(String command) throws Exception {
            throw none();
        }

        @Override
        public String activity() {
            return "idle";
        }

        @Override
        public Screenshot screenshot(int maxWidth) throws Exception {
            throw none();
        }
    };
}
