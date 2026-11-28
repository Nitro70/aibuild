package dev.nitro.aibuild.fabric.mcp;

import dev.nitro.aibuild.core.mcp.McpServer.ToolException;
import dev.nitro.aibuild.core.plan.Pos;
import dev.nitro.aibuild.core.scene.SceneGrid;
import dev.nitro.aibuild.core.transform.CoordinateTransform;
import dev.nitro.aibuild.fabric.AiBuildMod;
import dev.nitro.aibuild.fabric.build.ActiveBuild;
import dev.nitro.aibuild.fabric.undo.BuildSnapshot;
import dev.nitro.aibuild.fabric.world.Aim;
import dev.nitro.aibuild.fabric.world.BlockStates;
import dev.nitro.aibuild.fabric.world.Marks;
import dev.nitro.aibuild.fabric.world.SceneCapture;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Works on a server's own world: singleplayer's integrated server, or a
 * dedicated server. Blocks are written directly with the same three pass build
 * as {@code /aibuild}, so redstone stays quiet until everything is down.
 *
 * <p>Builds are driven by tasks handed to the server one step at a time, not by
 * the tick event. A singleplayer game stops ticking while its pause menu is open,
 * which is exactly when someone has tabbed out to talk to an agent; tasks still
 * run then, so the build finishes and shows up when they come back.
 */
public final class ServerWorldBackend implements WorldBackend {

    /** Undo history owner for builds made while nobody is online. */
    private static final UUID NOBODY = new UUID(0L, 0x41494255494c44L);

    private static final long STEP_TIMEOUT_SECONDS = 60;

    /** One agent build at a time, across every backend instance. */
    private static final ReentrantLock BUILDING = new ReentrantLock();
    private static volatile ActiveBuild current;

    private final MinecraftServer server;
    private final Supplier<UUID> preferredPlayer;
    private final String label;
    private final Screenshotter screenshotter;

    /** Takes a picture of the game window; only the client can. */
    @FunctionalInterface
    public interface Screenshotter {
        Screenshot take(int maxWidth) throws Exception;
    }

    /**
     * @param preferredPlayer whose world this is, in singleplayer; null to take
     *                        whoever is online first
     * @param screenshotter   null where there is no game window
     */
    public ServerWorldBackend(MinecraftServer server, Supplier<UUID> preferredPlayer, String label,
                              Screenshotter screenshotter) {
        this.server = server;
        this.preferredPlayer = preferredPlayer;
        this.label = label;
        this.screenshotter = screenshotter;
    }

    @Override
    public String connection() {
        return label + ". Blocks are written directly, with redstone held still until the build is complete.";
    }

    // ---------------------------------------------------------------- reading

    private ServerPlayer pickPlayer() {
        if (preferredPlayer != null) {
            UUID id = preferredPlayer.get();
            if (id != null) {
                ServerPlayer player = server.getPlayerList().getPlayer(id);
                if (player != null) {
                    return player;
                }
            }
        }
        List<ServerPlayer> online = server.getPlayerList().getPlayers();
        return online.isEmpty() ? null : online.get(0);
    }

    @Override
    public PlayerView player() throws Exception {
        PlayerView view = onServer(() -> {
            ServerPlayer player = pickPlayer();
            if (player == null) {
                return null;
            }
            ServerLevel level = (ServerLevel) player.level();
            Aim.Target aim = Aim.lookTarget(player, 256);
            String aimBlock = aim == null ? null : BlockStates.toCommandString(level.getBlockState(
                    new BlockPos(aim.block().x(), aim.block().y(), aim.block().z())));
            String dimension = SceneCapture.dimensionOf(level);
            return new PlayerView(player.getGameProfile().name(), player.getUUID(), dimension,
                    player.getX(), player.getY(), player.getZ(), Aim.feet(player),
                    player.getYRot(), player.getXRot(), aim, aimBlock,
                    player.gameMode().getName(), level.getOverworldClockTime(), server.isPaused(),
                    Marks.in(player.getUUID(), dimension));
        });
        if (view == null) {
            throw new ToolException("Nobody is in the world yet, so there is no player to build for.");
        }
        return view;
    }

    @Override
    public SceneGrid capture(String dimension, CoordinateTransform frame, Pos min, Pos max) throws Exception {
        return onServer(() -> SceneCapture.capture(levelFor(dimension), frame, min, max));
    }

    /** Must run on the server thread. */
    private ServerLevel levelFor(String dimension) throws ToolException {
        if (dimension == null || dimension.isBlank()) {
            ServerPlayer player = pickPlayer();
            return player != null ? (ServerLevel) player.level() : server.overworld();
        }
        String wanted = dimension.toLowerCase(Locale.ROOT).trim();
        if (!wanted.contains(":")) {
            wanted = "minecraft:" + (wanted.equals("nether") ? "the_nether" : wanted.equals("end") ? "the_end" : wanted);
        }
        List<String> known = new ArrayList<>();
        for (ServerLevel level : server.getAllLevels()) {
            String id = SceneCapture.dimensionOf(level);
            if (id.equals(wanted)) {
                return level;
            }
            known.add(id);
        }
        throw new ToolException("No dimension '" + dimension + "'. This world has: " + String.join(", ", known));
    }

    // --------------------------------------------------------------- building

    @Override
    public BuildOutcome build(BuildJob job) throws Exception {
        if (!BUILDING.tryLock()) {
            throw new ToolException("Another agent build is still running. Wait for it, or call cancel.");
        }
        try {
            record Start(ServerLevel level, UUID owner, boolean busy) {}
            Start start = onServer(() -> {
                ServerLevel level = levelFor(job.dimension());
                ServerPlayer player = pickPlayer();
                UUID owner = player != null ? player.getUUID() : NOBODY;
                return new Start(level, owner, AiBuildMod.scheduler().isBuilding(owner));
            });
            if (start.busy()) {
                throw new ToolException("An /aibuild build is still placing blocks. Wait for it, or call cancel.");
            }

            BuildSnapshot snapshot = new BuildSnapshot(job.name(), start.level().dimension());
            ActiveBuild build = new ActiveBuild(start.owner(), start.level(), job.name(), job.placements(),
                    job.transform(), false, snapshot);
            current = build;
            try {
                while (!onServer(() -> build.tick(job.speed()))) {
                    // Each step is its own task, so the server keeps ticking in between.
                    if (job.paced()) {
                        Thread.sleep(50);
                    }
                }
            } finally {
                current = null;
                onServer(() -> {
                    // Pushed whatever happened, so a half finished build can still be undone.
                    AiBuildMod.undoStore().push(start.owner(), snapshot);
                    if (job.announce()) {
                        announce(start.owner(), build);
                    }
                    return null;
                });
            }
            return new BuildOutcome(build.plannedCount(), build.placedCount(), build.skippedCount(),
                    build.reshapedCount(), 0, build.isCancelled(), null);
        } finally {
            BUILDING.unlock();
        }
    }

    private void announce(UUID owner, ActiveBuild build) {
        ServerPlayer player = server.getPlayerList().getPlayer(owner);
        if (player == null) {
            return;
        }
        String text = build.isCancelled()
                ? "Agent build " + build.planName() + " cancelled after " + build.placedCount() + " blocks."
                : "Agent built " + build.planName() + ": " + build.placedCount() + " blocks.";
        player.sendSystemMessage(Component.literal("[AIBuild] " + text + " /aibuild undo removes it.")
                .withStyle(ChatFormatting.AQUA));
    }

    @Override
    public String undo() throws Exception {
        return onServer(() -> {
            ServerPlayer player = pickPlayer();
            UUID owner = player != null ? player.getUUID() : NOBODY;
            BuildSnapshot next = AiBuildMod.undoStore().peek(owner);
            if (next == null && player != null) {
                // Builds made while nobody was online sit under the placeholder owner.
                owner = NOBODY;
                next = AiBuildMod.undoStore().peek(owner);
            }
            if (next == null) {
                return "Nothing to undo.";
            }
            ServerLevel level = server.getLevel(next.dimension());
            if (level == null) {
                return "The last build was in a dimension that is not loaded, so it cannot be undone now.";
            }
            BuildSnapshot restored = AiBuildMod.undoStore().undo(owner, level);
            return "Undid " + restored.name() + ": put back " + restored.size() + " blocks.";
        });
    }

    @Override
    public boolean cancel() throws Exception {
        return onServer(() -> {
            boolean any = false;
            ActiveBuild running = current;
            if (running != null) {
                running.cancel();
                any = true;
            }
            ServerPlayer player = pickPlayer();
            if (player != null && AiBuildMod.scheduler().cancel(player.getUUID())) {
                any = true;
            }
            return any;
        });
    }

    @Override
    public String activity() {
        ActiveBuild running = current;
        if (running != null) {
            return "placing \"" + running.planName() + "\", " + Math.round(running.progress() * 100) + "% done";
        }
        return "idle";
    }

    // --------------------------------------------------------------- commands

    @Override
    public List<String> runCommand(String command) throws Exception {
        return onServer(() -> {
            List<String> lines = Collections.synchronizedList(new ArrayList<>());
            CommandSource capture = new CommandSource() {
                @Override
                public void sendSystemMessage(Component message) {
                    lines.add(message.getString());
                }

                @Override
                public boolean acceptsSuccess() {
                    return true;
                }

                @Override
                public boolean acceptsFailure() {
                    return true;
                }

                @Override
                public boolean shouldInformAdmins() {
                    return false;
                }
            };
            ServerPlayer player = pickPlayer();
            // As the player, with the player's own permissions, so this can never do
            // more than they could by typing it.
            CommandSourceStack source = (player != null ? player.createCommandSourceStack()
                    : server.createCommandSourceStack()).withSource(capture);
            server.getCommands().performPrefixedCommand(source, command);
            return new ArrayList<>(lines);
        });
    }

    @Override
    public Screenshot screenshot(int maxWidth) throws Exception {
        if (screenshotter == null) {
            throw new ToolException("This is a dedicated server with no game window to take a picture of.");
        }
        return screenshotter.take(maxWidth);
    }

    // ------------------------------------------------------------------ helpers

    /** A task that may throw, run on the server thread. */
    @FunctionalInterface
    private interface ServerTask<T> {
        T run() throws Exception;
    }

    private <T> T onServer(ServerTask<T> task) throws Exception {
        if (server.isSameThread()) {
            return task.run();
        }
        try {
            return server.submit(() -> {
                try {
                    return task.run();
                } catch (Exception e) {
                    throw new Wrapped(e);
                }
            }).get(STEP_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Wrapped wrapped) {
                throw wrapped.inner;
            }
            if (cause instanceof Exception exception) {
                throw exception;
            }
            throw e;
        } catch (java.util.concurrent.TimeoutException e) {
            throw new ToolException("The game did not answer within " + STEP_TIMEOUT_SECONDS
                    + " seconds. It may be loading or frozen.");
        }
    }

    /** Carries a checked exception out of a Supplier. */
    private static final class Wrapped extends RuntimeException {
        final Exception inner;

        Wrapped(Exception inner) {
            super(inner);
            this.inner = inner;
        }
    }
}
