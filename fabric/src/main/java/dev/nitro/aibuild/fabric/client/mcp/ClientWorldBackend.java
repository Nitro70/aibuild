package dev.nitro.aibuild.fabric.client.mcp;

import dev.nitro.aibuild.core.mcp.McpServer.ToolException;
import dev.nitro.aibuild.core.plan.Pos;
import dev.nitro.aibuild.core.scene.SceneGrid;
import dev.nitro.aibuild.core.transform.CoordinateTransform;
import dev.nitro.aibuild.fabric.AiBuildMod;
import dev.nitro.aibuild.fabric.client.CommandBuildRunner;
import dev.nitro.aibuild.fabric.client.ServerCapabilities;
import dev.nitro.aibuild.fabric.mcp.WorldBackend;
import dev.nitro.aibuild.fabric.world.Aim;
import dev.nitro.aibuild.fabric.world.BlockStates;
import dev.nitro.aibuild.fabric.world.Marks;
import dev.nitro.aibuild.fabric.world.SceneCapture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * For a multiplayer server that does not run AIBuild: reads the client's own copy
 * of the world and builds by sending /setblock and /fill, which needs operator.
 *
 * <p>The client only holds the chunks around the player, so reading further out
 * comes back as unknown, and anything built there fails with "not loaded".
 */
public final class ClientWorldBackend implements WorldBackend {

    /** Long enough for a large build sent at a gentle rate. */
    private static final long BUILD_TIMEOUT_MINUTES = 15;

    private final Minecraft client;

    public ClientWorldBackend(Minecraft client) {
        this.client = client;
    }

    @Override
    public String connection() {
        String server = client.getCurrentServer() != null ? client.getCurrentServer().ip : "a server";
        return "multiplayer on " + server + ", which does not run AIBuild, so blocks go in as /setblock and /fill "
                + "commands (needs operator). Only the chunks near the player can be read.";
    }

    @Override
    public PlayerView player() throws Exception {
        return onClient(() -> {
            LocalPlayer player = client.player;
            ClientLevel level = client.level;
            if (player == null || level == null) {
                throw new ToolException("Not in a world yet.");
            }
            Aim.Target aim = Aim.lookTarget(player, 256);
            String aimBlock = aim == null ? null : BlockStates.toCommandString(level.getBlockState(
                    new BlockPos(aim.block().x(), aim.block().y(), aim.block().z())));
            String dimension = SceneCapture.dimensionOf(level);
            return new PlayerView(player.getGameProfile().name(), player.getUUID(), dimension,
                    player.getX(), player.getY(), player.getZ(), Aim.feet(player), player.getYRot(),
                    player.getXRot(), aim, aimBlock, player.gameMode().getName(),
                    level.getOverworldClockTime(), false, Marks.in(player.getUUID(), dimension));
        });
    }

    @Override
    public SceneGrid capture(String dimension, CoordinateTransform frame, Pos min, Pos max) throws Exception {
        return onClient(() -> {
            ClientLevel level = client.level;
            if (level == null) {
                throw new ToolException("Not in a world yet.");
            }
            checkDimension(level, dimension);
            return SceneCapture.capture(level, frame, min, max);
        });
    }

    private static void checkDimension(ClientLevel level, String dimension) throws ToolException {
        if (dimension == null || dimension.isBlank()) {
            return;
        }
        String here = SceneCapture.dimensionOf(level);
        String wanted = dimension.toLowerCase(Locale.ROOT).replace("minecraft:", "");
        if (!here.replace("minecraft:", "").equals(wanted)) {
            throw new ToolException("On a server without AIBuild only the player's own dimension (" + here
                    + ") can be seen and built in.");
        }
    }

    @Override
    public BuildOutcome build(BuildJob job) throws Exception {
        CompletableFuture<CommandBuildRunner.Result> done = onClient(() -> {
            ClientLevel level = client.level;
            if (level == null) {
                throw new ToolException("Not in a world yet.");
            }
            checkDimension(level, job.dimension());
            ServerCapabilities caps = ServerCapabilities.read(client);
            if (!caps.canUseCommands()) {
                throw new ToolException("This server does not let the player run " + caps.missingForCommands()
                        + ", which building here needs (operator).");
            }
            if (CommandBuildRunner.isBusy()) {
                throw new ToolException("A build is already being sent. Wait for it, or call cancel.");
            }
            CompletableFuture<CommandBuildRunner.Result> started = CommandBuildRunner.startBuild(job.name(),
                    job.placements(), job.transform(), SceneCapture.dimensionOf(level), false,
                    job.paced() ? Math.max(1, job.speed()) : commandsPerTick(job.speed()));
            if (started == null) {
                throw new ToolException("Not connected.");
            }
            return started;
        });
        CommandBuildRunner.Result result = done.get(BUILD_TIMEOUT_MINUTES, TimeUnit.MINUTES);
        String note = result.firstFailure() == null ? null : "First failure: " + result.firstFailure();
        return new BuildOutcome(job.placements().size(), result.cancelled() ? 0 : result.blocks(), 0, 0,
                result.failed(), result.cancelled(), note);
    }

    /**
     * Commands mode sends commands, not blocks, and a fill can cover a whole wall.
     * Operators are not kicked for spam, so a fast agent build can go quicker than
     * the in game default, but not unboundedly.
     */
    private static int commandsPerTick(int blocksPerStep) {
        if (blocksPerStep <= 0) {
            return 200;
        }
        return Math.max(1, Math.min(200, blocksPerStep / 20));
    }

    @Override
    public String undo() throws Exception {
        CompletableFuture<CommandBuildRunner.Result> done = onClient(() -> {
            if (CommandBuildRunner.isBusy()) {
                throw new ToolException("A build is still being sent. Wait for it, or call cancel.");
            }
            return CommandBuildRunner.startUndoJob();
        });
        if (done == null) {
            return "Nothing to undo.";
        }
        CommandBuildRunner.Result result = done.get(BUILD_TIMEOUT_MINUTES, TimeUnit.MINUTES);
        return "Undid " + result.name() + ": " + result.blocks() + " blocks put back"
                + (result.failed() > 0 ? ", " + result.failed() + " commands failed." : ".");
    }

    @Override
    public boolean cancel() throws Exception {
        return onClient(CommandBuildRunner::cancel);
    }

    @Override
    public String activity() {
        String active = CommandBuildRunner.describeActive();
        return active == null ? "idle" : active;
    }

    @Override
    public List<String> runCommand(String command) throws Exception {
        long mark = onClient(() -> {
            if (client.getConnection() == null) {
                throw new ToolException("Not connected.");
            }
            long position = RecentChat.mark();
            // The raw packet, so the client's own command dispatcher does not take it.
            client.getConnection().send(new ServerboundChatCommandPacket(command));
            return position;
        });
        // The server answers within a tick or two; give it a moment to arrive.
        Thread.sleep(800);
        return RecentChat.since(mark);
    }

    @Override
    public Screenshot screenshot(int maxWidth) throws Exception {
        return ClientScreenshot.take(maxWidth);
    }

    @FunctionalInterface
    private interface ClientTask<T> {
        T run() throws Exception;
    }

    private <T> T onClient(ClientTask<T> task) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        client.execute(() -> {
            try {
                result.complete(task.run());
            } catch (Throwable e) {
                result.completeExceptionally(e);
            }
        });
        try {
            return result.get(30, TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            if (e.getCause() instanceof Exception cause) {
                throw cause;
            }
            throw e;
        } catch (java.util.concurrent.TimeoutException e) {
            AiBuildMod.LOGGER.warn("AIBuild MCP: the game did not answer in time");
            throw new ToolException("The game did not answer within 30 seconds. It may be loading.");
        }
    }
}
