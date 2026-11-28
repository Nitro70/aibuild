package dev.nitro.aibuild.fabric.mcp;

import dev.nitro.aibuild.core.config.AiBuildConfig;
import dev.nitro.aibuild.core.mcp.McpServer;
import dev.nitro.aibuild.fabric.AiBuildMod;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.util.function.Supplier;

/**
 * Owns the MCP server's lifetime: opens it, reopens it when its settings change,
 * and closes it when the game does.
 *
 * <p>On the client it runs for as long as the game is open, so an agent can
 * connect before a world is loaded and is simply told there is no world yet. On a
 * dedicated server it runs while the server does.
 */
public final class McpHost {

    private static McpServer server;
    private static String signature;

    private McpHost() {}

    /**
     * Starts, restarts or stops the server to match the config.
     *
     * @return a line worth logging or showing, or null when nothing changed
     */
    public static synchronized String apply(AiBuildConfig config, Supplier<WorldBackend> backends) {
        String wanted = config.mcpEnabled + "|" + config.mcpBindAddress + "|" + config.mcpPort + "|" + config.mcpToken;
        if (wanted.equals(signature) && (server != null || !config.mcpEnabled)) {
            return null;
        }
        stop();
        signature = wanted;
        if (!config.mcpEnabled) {
            return "AIBuild MCP is off (mcpEnabled is false).";
        }

        String version = FabricLoader.getInstance().getModContainer(AiBuildMod.MOD_ID)
                .map(container -> container.getMetadata().getVersion().getFriendlyString())
                .orElse("dev");
        McpServer created = new McpServer("aibuild", version, McpTools.INSTRUCTIONS, McpTools.create(backends))
                .onError(AiBuildMod.LOGGER::warn);
        try {
            created.start(config.mcpBindAddress, config.mcpPort, config.mcpToken);
        } catch (IOException e) {
            signature = null;
            return "AIBuild MCP could not open " + config.mcpBindAddress + ":" + config.mcpPort + " (" + e.getMessage()
                    + "). Another copy of the game may have it; change mcpPort in config/aibuild.json.";
        } catch (IllegalStateException e) {
            return "AIBuild MCP not started: " + e.getMessage();
        }
        server = created;
        return "AIBuild MCP listening on " + url(config);
    }

    public static synchronized void stop() {
        if (server != null) {
            server.stop();
            server = null;
        }
        signature = null;
    }

    public static synchronized boolean running() {
        return server != null && server.isRunning();
    }

    public static String url(AiBuildConfig config) {
        String host = config.mcpBindAddress.contains(":") ? "[" + config.mcpBindAddress + "]" : config.mcpBindAddress;
        return "http://" + host + ":" + config.mcpPort + "/mcp";
    }
}
