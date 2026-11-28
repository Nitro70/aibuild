package dev.nitro.aibuild.fabric.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.nitro.aibuild.core.BuildPipeline;
import dev.nitro.aibuild.core.config.AiBuildConfig;
import dev.nitro.aibuild.core.config.ProviderSettings;
import dev.nitro.aibuild.core.llm.LlmClientFactory;
import dev.nitro.aibuild.core.llm.Provider;
import dev.nitro.aibuild.core.mcp.McpServer;
import dev.nitro.aibuild.core.mcp.McpServer.Content;
import dev.nitro.aibuild.core.mcp.McpServer.Tool;
import dev.nitro.aibuild.core.mcp.McpServer.ToolException;
import dev.nitro.aibuild.core.mcp.McpServer.ToolResult;
import dev.nitro.aibuild.core.order.PlacementOrderer;
import dev.nitro.aibuild.core.order.PlanExpander;
import dev.nitro.aibuild.core.plan.BlockSpec;
import dev.nitro.aibuild.core.plan.BuildPlan;
import dev.nitro.aibuild.core.plan.Op;
import dev.nitro.aibuild.core.plan.Placement;
import dev.nitro.aibuild.core.plan.Pos;
import dev.nitro.aibuild.core.scene.BoxMerger;
import dev.nitro.aibuild.core.scene.SceneDescriber;
import dev.nitro.aibuild.core.scene.SceneGrid;
import dev.nitro.aibuild.core.target.BuildTarget;
import dev.nitro.aibuild.core.transform.Cardinal;
import dev.nitro.aibuild.core.transform.CoordinateTransform;
import dev.nitro.aibuild.core.transform.PlanRotation;
import dev.nitro.aibuild.core.validate.PlanValidator;
import dev.nitro.aibuild.core.validate.ValidationResult;
import dev.nitro.aibuild.fabric.AiBuildMod;
import dev.nitro.aibuild.fabric.build.BuildPreparer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The tools an agent gets over MCP.
 *
 * <p>Answers are plain text written to be read by a model: short, in world
 * coordinates, and in the same block notation the build tool takes back, so what
 * an agent reads it can write straight back.
 */
public final class McpTools {

    public static final String INSTRUCTIONS = """
            Build in the user's Minecraft world (Java Edition 26.3, AIBuild mod).
            Coordinates are world coordinates: +X east, -X west, +Z south, -Z north, +Y up.
            Start with get_status: it says where the player is, which way they face and the
            block their crosshair is on, so "build it where I'm looking" means that block.
            Then look_around to see the ground height, what the ground is made of and what is
            already built, and read_blocks for the exact blocks in a small box.
            Build with build: a list of blocks and boxes with full block states, e.g.
            oak_stairs[facing=east,half=bottom]. Leave out connection properties on panes,
            fences and walls and the shape of stairs; the game joins them up. block_info lists
            the states a block accepts. Every build can be reverted with undo, and the player
            can also run /aibuild undo in game.
            Prefer building on the ground that is there and keep clear of the player's position.
            For a large build, build in parts and check with look_around or screenshot between them.
            """;

    private static final int READ_LIMIT = 32768;

    private final Supplier<WorldBackend> backends;

    private McpTools(Supplier<WorldBackend> backends) {
        this.backends = backends;
    }

    public static List<Tool> create(Supplier<WorldBackend> backends) {
        return new McpTools(backends).all();
    }

    private WorldBackend backend() {
        return backends.get();
    }

    private static AiBuildConfig config() {
        return AiBuildMod.config();
    }

    private List<Tool> all() {
        List<Tool> tools = new ArrayList<>();

        tools.add(new Tool("get_status", "Player and world status",
                "Where the player is (position, dimension, facing), the block their crosshair is on and where a "
                        + "build pointed there would start, their saved marks, the time, whether the game is paused, "
                        + "and what is being built. Call this first.",
                McpServer.schema().build(), true, args -> status()));

        tools.add(new Tool("look_around", "See the surroundings",
                "Describes an area: a map of ground height per column, a map of surface blocks, every block that is "
                        + "not natural ground merged into boxes (houses, trunks, redstone), tree canopies, the "
                        + "player's position and marks. Defaults to around the player.",
                McpServer.schema()
                        .integer("x", "Centre X. Default: the player's position.")
                        .integer("y", "Centre Y. Default: the player's feet.")
                        .integer("z", "Centre Z. Default: the player's position.")
                        .integer("radius", "How far to look on X and Z, 1 to 96. Default 16.")
                        .integer("below", "How far below the centre, default 8.")
                        .integer("above", "How far above the centre, default 24.")
                        .string("dimension", "e.g. minecraft:the_nether. Default: the player's.")
                        .build(), true, this::lookAround));

        tools.add(new Tool("read_blocks", "Read exact blocks",
                "Every block in a box, with its full state, merged into boxes of identical blocks. Up to "
                        + READ_LIMIT + " blocks. Air is left out unless include_air is true.",
                McpServer.schema()
                        .integer("x1", "First corner X").integer("y1", "First corner Y").integer("z1", "First corner Z")
                        .integer("x2", "Opposite corner X").integer("y2", "Opposite corner Y").integer("z2", "Opposite corner Z")
                        .bool("include_air", "List air too. Default false.")
                        .string("dimension", "Default: the player's.")
                        .required("x1", "y1", "z1", "x2", "y2", "z2")
                        .build(), true, this::readBlocks));

        JsonObject blockItem = McpServer.schema()
                .string("block", "Block with state, e.g. stone_bricks or spruce_door[facing=north,half=lower]. "
                        + "minecraft: is assumed. Use air to clear.")
                .integer("x", "X, or first corner X of a box").integer("y", "Y, or first corner Y")
                .integer("z", "Z, or first corner Z")
                .integer("x2", "Opposite corner X. Give x2, y2 and z2 to fill a box.")
                .integer("y2", "Opposite corner Y").integer("z2", "Opposite corner Z")
                .required("block", "x", "y", "z")
                .build();
        JsonObject blockList = new JsonObject();
        blockList.addProperty("type", "array");
        blockList.addProperty("description", "Blocks and boxes to place. Order does not matter: support blocks are "
                + "placed before things that hang on them, and later entries win where two overlap.");
        blockList.add("items", blockItem);
        JsonObject originSchema = McpServer.schema().integer("x", "X").integer("y", "Y").integer("z", "Z")
                .required("x", "y", "z").build();
        originSchema.addProperty("description", "If given, block coordinates are relative to this point.");

        tools.add(new Tool("build", "Place blocks",
                "Places blocks and filled boxes in the world, then joins up panes, fences and stairs and lets redstone "
                        + "update once everything is down. Coordinates are world coordinates unless origin is given. "
                        + "Every block id and state is checked first; nothing is placed if any is wrong. The player can "
                        + "undo it, and so can the undo tool.",
                McpServer.schema()
                        .string("name", "Short name for the build, shown to the player and in undo.")
                        .raw("blocks", blockList)
                        .raw("origin", originSchema)
                        .integer("speed", "Blocks per game tick (20 ticks a second), to let the player watch it "
                                + "go up, e.g. 20. Leave out to place it as fast as the game allows.")
                        .string("dimension", "Default: the player's.")
                        .required("blocks")
                        .build(), false, this::build));

        tools.add(new Tool("undo", "Undo the last build",
                "Puts back what the most recent build replaced, whether it came from this tool, ai_build or the "
                        + "player's own /aibuild.",
                McpServer.schema().build(), false, args -> ToolResult.text(backend().undo())));

        tools.add(new Tool("cancel", "Stop a build",
                "Stops a build that is still being placed. What was placed so far stays, and undo removes it.",
                McpServer.schema().build(), false,
                args -> ToolResult.text(backend().cancel() ? "Stopping it." : "Nothing is being built.")));

        tools.add(new Tool("block_info", "Look up blocks",
                "With an exact id (oak_stairs), lists every state property it accepts and the legal values, default "
                        + "first. Otherwise searches block ids containing the text.",
                McpServer.schema().string("query", "A block id or part of one").required("query").build(),
                true, this::blockInfo));

        tools.add(new Tool("run_command", "Run a game command",
                "Runs one command as the player, with the player's own permissions (so /tp, /time, /weather, /give "
                        + "need cheats on or operator), and returns what it printed. No leading slash needed.",
                McpServer.schema().string("command", "e.g. time set day").required("command").build(),
                false, this::runCommand));

        tools.add(new Tool("ai_build", "Ask the mod's own AI to build",
                "Hands a description to the AI provider configured in the mod (this spends the player's own API "
                        + "credit), which sees the surroundings and builds it. Same as the player typing /aibuild. "
                        + "Where: x,y,z if given, else where the player is looking.",
                McpServer.schema()
                        .string("prompt", "What to build")
                        .integer("x", "Where to build, X. Give x, y and z together.")
                        .integer("y", "Y of the first layer of the build")
                        .integer("z", "Z")
                        .oneOf("front", "Which side the front faces. Default: toward the player.",
                                "north", "east", "south", "west")
                        .required("prompt")
                        .build(), false, this::aiBuild));

        tools.add(new Tool("screenshot", "See the game window",
                "A picture of what the player sees right now. Needs the game client; the pause menu shows in it "
                        + "if the game is paused.",
                McpServer.schema().integer("width", "Width in pixels, 320 to 1920. Default 1280.").build(),
                true, this::screenshot));

        return tools;
    }

    // ----------------------------------------------------------------- status

    private ToolResult status() throws Exception {
        WorldBackend backend = backend();
        StringBuilder out = new StringBuilder();
        out.append("Game: ").append(backend.connection()).append('\n');
        WorldBackend.PlayerView p = playerOrNull(backend);
        if (p == null) {
            if (backend.connection().equals("not in a world")) {
                backend.player();
            }
            out.append("Player: nobody is online. Tools that need a place take x, y, z; chunks nobody is near ")
                    .append("are not loaded, so read them after run_command forceload add.\n");
            out.append("Building: ").append(backend.activity()).append('\n');
            appendLimits(out);
            return ToolResult.text(out.toString());
        }
        out.append(String.format(Locale.ROOT, "Player: %s in %s at %.1f, %.1f, %.1f (standing in block %s), %s%n",
                p.name(), p.dimension(), p.x(), p.y(), p.z(), p.feet(), p.gameMode()));
        out.append(String.format(Locale.ROOT, "Facing: %s (yaw %.0f, pitch %.0f; pitch above 0 is looking down)%n",
                Cardinal.fromYaw(p.yaw()).name().toLowerCase(Locale.ROOT), p.yaw(), p.pitch()));
        if (p.aim() != null) {
            out.append(String.format(Locale.ROOT,
                    "Looking at: %s at %s (%s face, %.1f blocks away). Something built there would start at %s.%n",
                    p.aimBlock(), p.aim().block(), p.aim().face(), p.aim().distance(), p.aim().origin()));
        } else {
            out.append("Looking at: nothing within 256 blocks (sky or out of range).\n");
        }
        if (p.marks().isEmpty()) {
            out.append("Marks: none. The player makes them with /aibuild mark <name> while looking at a spot.\n");
        } else {
            out.append("Marks: ");
            List<String> parts = new ArrayList<>();
            p.marks().forEach((name, pos) -> parts.add(name + " at " + pos));
            out.append(String.join("; ", parts)).append('\n');
        }
        long time = Math.floorMod(p.dayTime(), 24000L);
        out.append("Time of day: ").append(time).append(" (0 sunrise, 6000 noon, 12000 sunset, 18000 midnight), day ")
                .append(p.dayTime() / 24000L + 1).append('\n');
        if (p.paused()) {
            out.append("PAUSED: the pause menu is open, so the world is frozen. Builds still go in, but the player only "
                    + "sees them once they unpause. Pressing F3+P in game stops it pausing when the window loses focus.\n");
        }
        out.append("Building: ").append(backend.activity()).append('\n');
        appendLimits(out);
        return ToolResult.text(out.toString());
    }

    private static void appendLimits(StringBuilder out) {
        AiBuildConfig config = config();
        Provider provider = config.activeProvider();
        ProviderSettings settings = config.settingsFor(provider);
        boolean hasKey = !provider.requiresApiKey()
                || !LlmClientFactory.resolveApiKey(provider, settings).isBlank();
        out.append("ai_build uses: ").append(provider.displayName()).append(", model ")
                .append(settings.modelOrDefault(provider.defaultModel()))
                .append(hasKey ? "" : " (NO KEY SET, so ai_build will fail)")
                .append(config.mcpAllowAiBuild ? "" : " (ai_build is switched off in the config)").append('\n');
        out.append("Limits per build: ").append(config.mcpMaxBlocks).append(" blocks, ")
                .append(config.mcpMaxSpan).append(" across.");
    }

    // ------------------------------------------------------------------ seeing

    private ToolResult lookAround(JsonObject args) throws Exception {
        WorldBackend backend = backend();
        WorldBackend.PlayerView player = playerOrNull(backend);
        String dimension = optString(args, "dimension");

        Pos centre;
        if (args.has("x") && args.has("z")) {
            int y = args.has("y") ? args.get("y").getAsInt() : player != null ? player.feet().y() : 64;
            centre = new Pos(args.get("x").getAsInt(), y, args.get("z").getAsInt());
        } else if (player != null) {
            centre = player.feet();
        } else {
            throw new ToolException("Nobody is in the world, so give x, y and z to look around.");
        }

        int radius = clamp(optInt(args, "radius", 16), 1, 96);
        int below = clamp(optInt(args, "below", 8), 0, 128);
        int above = clamp(optInt(args, "above", 24), 0, 160);
        SceneGrid grid = backend.capture(dimension, CoordinateTransform.IDENTITY,
                centre.plus(-radius, -below, -radius), centre.plus(radius, above, radius));

        boolean sameDimension = player != null && (dimension == null || dimension.isBlank()
                || player.dimension().endsWith(dimension.replace("minecraft:", "")));
        List<SceneDescriber.Mark> marks = new ArrayList<>();
        if (sameDimension) {
            player.marks().forEach((name, pos) -> marks.add(new SceneDescriber.Mark(name, pos)));
        }
        String text = SceneDescriber.describe(grid, sameDimension ? player.feet() : null, marks,
                SceneDescriber.Options.forWorld());
        return ToolResult.text(text);
    }

    private ToolResult readBlocks(JsonObject args) throws Exception {
        Pos a = new Pos(args.get("x1").getAsInt(), args.get("y1").getAsInt(), args.get("z1").getAsInt());
        Pos b = new Pos(args.get("x2").getAsInt(), args.get("y2").getAsInt(), args.get("z2").getAsInt());
        long volume = (long) (Math.abs(a.x() - b.x()) + 1) * (Math.abs(a.y() - b.y()) + 1) * (Math.abs(a.z() - b.z()) + 1);
        if (volume > READ_LIMIT) {
            throw new ToolException("That box holds " + volume + " blocks; read_blocks takes up to " + READ_LIMIT
                    + ". Use look_around for a big area, or read it in parts.");
        }
        boolean includeAir = args.has("include_air") && args.get("include_air").getAsBoolean();
        SceneGrid grid = backend().capture(optString(args, "dimension"), CoordinateTransform.IDENTITY, a, b);

        Map<String, Integer> labelOf = new HashMap<>();
        List<String> names = new ArrayList<>();
        names.add(null);
        int sx = grid.sizeX();
        int sy = grid.sizeY();
        int sz = grid.sizeZ();
        int[] labels = new int[(int) grid.volume()];
        int unknown = 0;
        for (int dy = 0; dy < sy; dy++) {
            for (int dz = 0; dz < sz; dz++) {
                for (int dx = 0; dx < sx; dx++) {
                    String block = grid.get(grid.minX() + dx, grid.minY() + dy, grid.minZ() + dz);
                    if (block == null) {
                        unknown++;
                        continue;
                    }
                    if (!includeAir && (block.equals("minecraft:air") || block.equals("minecraft:cave_air")
                            || block.equals("minecraft:void_air"))) {
                        continue;
                    }
                    int label = labelOf.computeIfAbsent(block, key -> {
                        names.add(key);
                        return names.size() - 1;
                    });
                    labels[(dy * sz + dz) * sx + dx] = label;
                }
            }
        }

        List<BoxMerger.Box> boxes = BoxMerger.merge(labels, sx, sy, sz);
        StringBuilder out = new StringBuilder();
        out.append("Blocks from ").append(grid.minX()).append(',').append(grid.minY()).append(',').append(grid.minZ())
                .append(" to ").append(grid.maxX()).append(',').append(grid.maxY()).append(',').append(grid.maxZ())
                .append(includeAir ? "" : ", air left out")
                .append(". States show only properties that differ from the block's default.\n");
        if (boxes.isEmpty()) {
            out.append(includeAir ? "Nothing readable.\n" : "Only air.\n");
        }
        for (BoxMerger.Box box : boxes) {
            out.append(grid.minX() + box.x1()).append(',').append(grid.minY() + box.y1()).append(',')
                    .append(grid.minZ() + box.z1());
            if (box.volume() > 1) {
                out.append(" to ").append(grid.minX() + box.x2()).append(',').append(grid.minY() + box.y2())
                        .append(',').append(grid.minZ() + box.z2());
            }
            String name = names.get(box.label());
            out.append(' ').append(name.startsWith("minecraft:") ? name.substring(10) : name).append('\n');
        }
        if (unknown > 0) {
            out.append(unknown).append(" blocks are in chunks that are not loaded, so they are unknown.\n");
        }
        return ToolResult.text(out.toString());
    }

    // ---------------------------------------------------------------- building

    private ToolResult build(JsonObject args) throws Exception {
        AiBuildConfig config = config();
        if (!args.has("blocks") || !args.get("blocks").isJsonArray()) {
            throw new ToolException("Give 'blocks', a list like [{\"block\":\"stone\",\"x\":1,\"y\":64,\"z\":2}].");
        }
        JsonArray list = args.getAsJsonArray("blocks");
        if (list.isEmpty()) {
            throw new ToolException("'blocks' is empty, so there is nothing to build.");
        }

        List<Op> ops = new ArrayList<>(list.size());
        List<String> problems = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            JsonElement element = list.get(i);
            if (!element.isJsonObject()) {
                problems.add("entry " + i + " is not an object");
                continue;
            }
            JsonObject entry = element.getAsJsonObject();
            try {
                BlockSpec block = BlockSpec.parse(entry.get("block").getAsString());
                Pos from = new Pos(entry.get("x").getAsInt(), entry.get("y").getAsInt(), entry.get("z").getAsInt());
                boolean box = entry.has("x2") || entry.has("y2") || entry.has("z2");
                if (box) {
                    Pos to = new Pos(intOr(entry, "x2", from.x()), intOr(entry, "y2", from.y()),
                            intOr(entry, "z2", from.z()));
                    ops.add(new Op.Fill(from, to, block));
                } else {
                    ops.add(new Op.Place(from, block));
                }
            } catch (RuntimeException e) {
                problems.add("entry " + i + ": " + (e.getMessage() == null ? "needs block, x, y and z" : e.getMessage()));
            }
        }
        if (!problems.isEmpty()) {
            throw new ToolException("Nothing was placed. " + String.join("; ", limit(problems, 20)));
        }

        String name = optString(args, "name");
        BuildPlan plan = new BuildPlan(name == null ? "agent build" : name, "", ops);

        // Positions are absolute here, so the usual radius check is replaced by a span check.
        PlanValidator validator = new PlanValidator(AiBuildMod.registry(), config.blacklist,
                Integer.MAX_VALUE / 4, Integer.MAX_VALUE / 4);
        ValidationResult validation = validator.validate(plan);
        if (!validation.ok()) {
            throw new ToolException("Nothing was placed, because some blocks are not valid:\n"
                    + validation.asFeedback(25) + "\nblock_info shows the states a block accepts.");
        }

        int[] bounds = bounds(ops);
        int span = Math.max(bounds[3] - bounds[0], Math.max(bounds[4] - bounds[1], bounds[5] - bounds[2])) + 1;
        if (span > config.mcpMaxSpan) {
            throw new ToolException("That build is " + span + " blocks across; the limit is " + config.mcpMaxSpan
                    + " (mcpMaxSpan in the config). Build it in parts.");
        }

        List<Placement> placements;
        try {
            placements = PlacementOrderer.order(PlanExpander.expand(plan, config.mcpMaxBlocks));
        } catch (PlanExpander.TooLargeException e) {
            throw new ToolException("That build is " + e.actual() + " blocks; the limit is " + e.limit()
                    + " (mcpMaxBlocks in the config). Build it in parts.");
        }

        Pos origin = new Pos(0, 0, 0);
        if (args.has("origin") && args.get("origin").isJsonObject()) {
            JsonObject o = args.getAsJsonObject("origin");
            origin = new Pos(o.get("x").getAsInt(), o.get("y").getAsInt(), o.get("z").getAsInt());
        }
        boolean paced = args.has("speed") && !args.get("speed").isJsonNull();
        int speed = paced ? Math.max(1, args.get("speed").getAsInt()) : config.mcpBlocksPerStep;

        long started = System.nanoTime();
        WorldBackend.BuildOutcome outcome = backend().build(new WorldBackend.BuildJob(plan.name(), placements,
                CoordinateTransform.at(origin), optString(args, "dimension"), speed, paced, true));
        double seconds = (System.nanoTime() - started) / 1e9;

        StringBuilder out = new StringBuilder();
        out.append(outcome.cancelled() ? "Cancelled " : "Built ").append(plan.name()).append(": ")
                .append(outcome.placed()).append(" of ").append(outcome.planned()).append(" blocks placed");
        if (outcome.skipped() > 0) {
            out.append(", ").append(outcome.skipped()).append(" skipped (outside the world's height limits)");
        }
        if (outcome.reshaped() > 0) {
            out.append(", ").append(outcome.reshaped()).append(" joined up to their neighbours");
        }
        if (outcome.failed() > 0) {
            out.append(", ").append(outcome.failed()).append(" commands failed");
        }
        out.append(String.format(Locale.ROOT, ", in %.1f s. Spans x %d..%d, y %d..%d, z %d..%d.",
                seconds, bounds[0] + origin.x(), bounds[3] + origin.x(), bounds[1] + origin.y(),
                bounds[4] + origin.y(), bounds[2] + origin.z(), bounds[5] + origin.z()));
        if (outcome.note() != null) {
            out.append(' ').append(outcome.note());
        }
        out.append(" undo reverts it.");
        return ToolResult.text(out.toString());
    }

    /** min x, y, z then max x, y, z over every op corner. */
    private static int[] bounds(List<Op> ops) {
        int[] b = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE,
                Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        for (Op op : ops) {
            List<Pos> corners = switch (op) {
                case Op.Place place -> List.of(place.pos());
                case Op.Fill fill -> List.of(fill.from(), fill.to());
            };
            for (Pos p : corners) {
                b[0] = Math.min(b[0], p.x());
                b[1] = Math.min(b[1], p.y());
                b[2] = Math.min(b[2], p.z());
                b[3] = Math.max(b[3], p.x());
                b[4] = Math.max(b[4], p.y());
                b[5] = Math.max(b[5], p.z());
            }
        }
        return b;
    }

    private ToolResult aiBuild(JsonObject args) throws Exception {
        AiBuildConfig config = config();
        if (!config.mcpAllowAiBuild) {
            throw new ToolException("ai_build is switched off (mcpAllowAiBuild in the config). Use build instead.");
        }
        String raw = args.get("prompt").getAsString().strip();
        if (raw.isEmpty()) {
            throw new ToolException("Say what to build.");
        }
        WorldBackend backend = backend();
        boolean hasTarget = args.has("x") && args.has("y") && args.has("z");
        WorldBackend.PlayerView player = hasTarget ? playerOrNull(backend) : backend.player();
        Pos feet = player != null ? player.feet()
                : new Pos(args.get("x").getAsInt(), args.get("y").getAsInt(), args.get("z").getAsInt());
        float yaw = player != null ? player.yaw() : 0f;

        Map<String, Pos> marks = player != null ? player.marks() : Map.of();
        BuildTarget.Parsed parsed = BuildTarget.parse(raw, marks);
        Pos target = null;
        if (args.has("x") && args.has("y") && args.has("z")) {
            target = new Pos(args.get("x").getAsInt(), args.get("y").getAsInt(), args.get("z").getAsInt());
            parsed = new BuildTarget.Parsed(BuildTarget.Kind.COORDS, new BuildTarget.Coord(target.x(), false),
                    new BuildTarget.Coord(target.y(), false), new BuildTarget.Coord(target.z(), false), null,
                    parsed.prompt());
        }
        BuildTarget.Resolved resolved = BuildTarget.resolve(parsed, feet, yaw,
                player == null || player.aim() == null ? null : player.aim().origin(), marks,
                config.buildWhereLooking, config.originOffset);

        PlanRotation rotation;
        String front = optString(args, "front");
        if (front != null) {
            // The plan's front is its north side; face it the way asked.
            rotation = switch (front.toLowerCase(Locale.ROOT)) {
                case "east" -> PlanRotation.CLOCKWISE_90;
                case "south" -> PlanRotation.CLOCKWISE_180;
                case "west" -> PlanRotation.COUNTERCLOCKWISE_90;
                default -> PlanRotation.NONE;
            };
        } else {
            rotation = config.rotateToPlayer ? PlanRotation.toFace(resolved.facing()) : PlanRotation.NONE;
        }
        CoordinateTransform transform = new CoordinateTransform(resolved.origin(), rotation);

        String context = "";
        if (config.seeSurroundings) {
            int r = config.sceneRadius;
            SceneGrid grid = backend.capture(null, transform, new Pos(-r, -config.sceneBelow, -r),
                    new Pos(r, config.sceneAbove, r));
            context = BuildPreparer.describe(grid, transform, player == null ? null : player.feet(), marks);
        }

        BuildPipeline pipeline = new BuildPipeline(LlmClientFactory.create(config), AiBuildMod.registry(), config);
        BuildPipeline.Result result;
        try {
            result = pipeline.run(parsed.prompt(), context);
        } catch (BuildPipeline.BuildFailedException e) {
            throw new ToolException("The mod's AI did not produce a build: " + e.getMessage());
        }

        WorldBackend.BuildOutcome outcome = backend.build(new WorldBackend.BuildJob(result.plan().name(),
                result.placements(), transform, null, config.mcpBlocksPerStep, false, true));
        StringBuilder out = new StringBuilder();
        out.append("Built ").append(result.plan().name()).append(' ').append(resolved.where()).append(": ")
                .append(outcome.placed()).append(" of ").append(outcome.planned()).append(" blocks");
        if (outcome.failed() > 0) {
            out.append(", ").append(outcome.failed()).append(" commands failed");
        }
        out.append(".");
        if (result.repaired()) {
            out.append(" Its first plan had invalid blocks and it fixed them.");
        }
        if (!result.plan().notes().isBlank()) {
            out.append("\nIts notes: ").append(result.plan().notes());
        }
        out.append("\nundo reverts it.");
        return ToolResult.text(out.toString());
    }

    // ------------------------------------------------------------------- other

    private ToolResult blockInfo(JsonObject args) {
        String query = args.get("query").getAsString().strip().toLowerCase(Locale.ROOT);
        String bare = query.contains("[") ? query.substring(0, query.indexOf('[')) : query;
        Identifier id = Identifier.tryParse(bare.contains(":") ? bare : "minecraft:" + bare);

        if (id != null && BuiltInRegistries.BLOCK.containsKey(id)) {
            Block block = BuiltInRegistries.BLOCK.getValue(id);
            BlockState defaults = block.defaultBlockState();
            StringBuilder out = new StringBuilder(id.toString());
            var properties = block.getStateDefinition().getProperties();
            if (properties.isEmpty()) {
                out.append(" has no state properties.");
                return ToolResult.text(out.toString());
            }
            out.append(" accepts:\n");
            for (Property<?> property : properties) {
                out.append("  ").append(property.getName()).append(": ").append(values(property, defaults)).append('\n');
            }
            out.append("Example: ").append(id.getPath()).append('[')
                    .append(properties.iterator().next().getName()).append("=...]");
            return ToolResult.text(out.toString());
        }

        String needle = bare.replace("minecraft:", "");
        List<String> matches = new ArrayList<>();
        for (Identifier key : BuiltInRegistries.BLOCK.keySet()) {
            if (key.toString().contains(needle)) {
                matches.add(key.getNamespace().equals("minecraft") ? key.getPath() : key.toString());
            }
        }
        matches.sort(String::compareTo);
        if (matches.isEmpty()) {
            return ToolResult.text("No block id contains '" + needle + "'.");
        }
        return ToolResult.text(matches.size() + " blocks contain '" + needle + "': "
                + String.join(", ", limit(matches, 120)));
    }

    /** Legal values with the default first, e.g. "north (default), east, south, west". */
    private static <T extends Comparable<T>> String values(Property<T> property, BlockState defaults) {
        T current = defaults.getValue(property);
        List<String> out = new ArrayList<>();
        out.add(property.getName(current) + " (default)");
        for (T value : property.getPossibleValues()) {
            if (!value.equals(current)) {
                out.add(property.getName(value));
            }
        }
        return String.join(", ", out);
    }

    private ToolResult runCommand(JsonObject args) throws Exception {
        if (!config().mcpAllowCommands) {
            throw new ToolException("Running commands is switched off (mcpAllowCommands in the config).");
        }
        String command = args.get("command").getAsString().strip();
        if (command.startsWith("/")) {
            command = command.substring(1);
        }
        if (command.isEmpty()) {
            throw new ToolException("Give a command.");
        }
        List<String> lines = backend().runCommand(command);
        if (lines.isEmpty()) {
            return ToolResult.text("Ran /" + command + ". It printed nothing.");
        }
        return ToolResult.text("Ran /" + command + ":\n" + String.join("\n", lines));
    }

    private ToolResult screenshot(JsonObject args) throws Exception {
        int width = clamp(optInt(args, "width", 1280), 320, 1920);
        WorldBackend.Screenshot shot = backend().screenshot(width);
        String caption = shot.width() + "x" + shot.height() + " view from the player's eyes."
                + (shot.note() == null ? "" : " " + shot.note());
        return new ToolResult(List.of(Content.image(shot.bytes(), shot.mimeType()), Content.text(caption)), false);
    }

    // ----------------------------------------------------------------- helpers

    private static WorldBackend.PlayerView playerOrNull(WorldBackend backend) throws Exception {
        try {
            return backend.player();
        } catch (ToolException e) {
            return null;
        }
    }

    private static String optString(JsonObject args, String key) {
        if (!args.has(key) || args.get(key).isJsonNull()) {
            return null;
        }
        String value = args.get(key).getAsString().strip();
        return value.isEmpty() ? null : value;
    }

    private static int optInt(JsonObject args, String key, int fallback) {
        return args.has(key) && !args.get(key).isJsonNull() ? args.get(key).getAsInt() : fallback;
    }

    private static int intOr(JsonObject entry, String key, int fallback) {
        return entry.has(key) && !entry.get(key).isJsonNull() ? entry.get(key).getAsInt() : fallback;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static List<String> limit(List<String> items, int max) {
        if (items.size() <= max) {
            return items;
        }
        List<String> out = new ArrayList<>(items.subList(0, max));
        out.add("... " + (items.size() - max) + " more");
        return out;
    }
}
