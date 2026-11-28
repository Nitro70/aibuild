package dev.nitro.aibuild.core.config;

import dev.nitro.aibuild.core.llm.Provider;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Everything tunable, in one place.
 *
 * <p>Mutable plain fields rather than a record, because Gson populates this
 * straight from the config file and anything the file leaves out has to keep its
 * default.
 *
 * <p>No secret has a value here. Keys are supplied by whoever installs the mod,
 * either in their own config file or through an environment variable, which is
 * what lets this source file live in a public repository.
 */
public final class AiBuildConfig {

    // ---------------------------------------------------------------- provider

    /**
     * Which provider to use. One of the ids from {@link Provider}: gemini, openai,
     * anthropic, claude-cli, deepseek, groq, xai, mistral, openrouter, together,
     * ollama, lmstudio, custom.
     */
    public String provider = Provider.GEMINI.id();

    /** Settings per provider, so switching does not lose the other one's key. */
    public Map<String, ProviderSettings> providers = defaultProviders();

    /** The Claude Code executable, for the claude-cli provider. */
    public String claudeCliPath = "claude";

    /** Extra flags for the Claude Code CLI. Normally left empty. */
    public List<String> claudeCliExtraArgs = new ArrayList<>();

    // ------------------------------------------------------------------- model

    /** Lower is more literal, higher is more inventive. */
    public double temperature = 0.4;

    /** Output token ceiling. Large builds need a large budget. */
    public int maxOutputTokens = 32768;

    public int requestTimeoutSeconds = 180;

    /**
     * How many times to retry when the provider says it is busy or rate limited,
     * waiting a little longer each time. Permanent errors such as a bad key are
     * never retried. 0 turns retrying off.
     *
     * <p>Kept low because a refused request is not free. On Gemini's free tier every
     * request counts against a limit of 20 a day per model, failed ones included, so
     * six retries on the model and six more on the fallback could spend most of a
     * day's allowance on one build that was never going to go through. Two catches
     * the random one second refusals, which usually clear on the next try.
     */
    public int maxRetries = 2;

    // ------------------------------------------------------------------ builds

    /** Hard cap on blocks in one build. */
    public long maxBlocks = 20000;

    /** Largest distance from the origin on X and Z. */
    public int maxRadius = 48;

    /** Largest distance from the origin on Y, in both directions. */
    public int maxHeight = 48;

    /** Blocks placed per tick while the build plays out. 0 places it all at once. */
    public int blocksPerTick = 12;

    /** How far in front of the player the origin sits. */
    public int originOffset = 3;

    /** Rotate the build so its front faces the player. */
    public boolean rotateToPlayer = true;

    /**
     * Flip repeater and comparator facing by 180 degrees.
     *
     * <p>An escape hatch, off by default. If contraptions come out with their
     * repeaters consistently backwards, turn this on rather than fighting the
     * prompt. See the README.
     */
    public boolean flipRepeaterFacing = false;

    /** Ask the model to fix its own plan once when validation fails. */
    public boolean repairOnInvalidPlan = true;

    // ------------------------------------------------------------ permissions

    /** Require operator permission to run /aibuild. */
    public boolean requireOperator = false;

    /** Seconds a player must wait between builds. 0 disables the cooldown. */
    public int cooldownSeconds = 0;

    /** How many builds per player can be undone. */
    public int undoHistory = 10;

    // ------------------------------------------------------------- build mode

    /**
     * How builds reach the world: auto, direct or commands. See {@link BuildMode}.
     * Auto uses the server mod when there is one and falls back to sending
     * /setblock and /fill commands when there is not.
     */
    public String buildMode = BuildMode.AUTO.id();

    /** In commands mode, how many commands the client sends per tick. */
    public int commandsPerTick = 16;

    /**
     * In commands mode, hide the "Changed the block at..." line each command
     * prints. A few hundred of those would bury the chat.
     */
    public boolean hideCommandFeedback = true;

    // ------------------------------------------------------------ control port

    /**
     * Open a local TCP port for driving the mod from outside the game.
     *
     * <p>Off by default, and for good reason: anything that can reach this port
     * can place blocks in the world and spend your API credit. It is a debugging
     * and automation tool, not a feature to leave running on a public server.
     */
    public boolean controlPortEnabled = false;

    public int controlPort = 25585;

    /**
     * Interface to listen on. Loopback only unless you have a specific reason.
     * Binding anywhere else without setting a token is refused outright.
     */
    public String controlBindAddress = "127.0.0.1";

    /** Shared secret. Required when binding to anything other than loopback. */
    public String controlToken = "";

    // ------------------------------------------------------------ surroundings

    /**
     * Show the model the blocks around the build: ground height, what the ground
     * is made of, and anything already built there. Lets it stand a build on
     * uneven ground, avoid what is in the way, and change an existing build when
     * asked ("add a second floor to my house").
     */
    public boolean seeSurroundings = true;

    /** How far the model can see from the build's origin, on X and Z. */
    public int sceneRadius = 16;

    /** How far below the origin it looks. */
    public int sceneBelow = 8;

    /** How far above the origin it looks. */
    public int sceneAbove = 24;

    // ---------------------------------------------------------- where it goes

    /**
     * Build where the crosshair points, when it points at a block in range.
     * Otherwise a build goes {@link #originOffset} blocks in front of the player.
     */
    public boolean buildWhereLooking = true;

    /** How far the crosshair can reach for {@link #buildWhereLooking}. */
    public int lookRange = 128;

    // -------------------------------------------------------------------- MCP

    /**
     * Run an MCP server so an agent (Claude Code, for one) can look at the world
     * and build directly, without typing in game. It listens on loopback only
     * unless {@link #mcpToken} is set, and refuses browser requests.
     */
    public boolean mcpEnabled = true;

    public int mcpPort = 25586;

    /** Loopback only unless a token is set. */
    public String mcpBindAddress = "127.0.0.1";

    /** Bearer token. Required when binding to anything other than loopback. */
    public String mcpToken = "";

    /** Largest single build through MCP. */
    public long mcpMaxBlocks = 250000;

    /** Largest size of an MCP build on any one axis. */
    public int mcpMaxSpan = 512;

    /** Blocks an MCP build places per step. 0 places it all in one go. */
    public int mcpBlocksPerStep = 4000;

    /** Allow the agent to run game commands (as the player, with the player's permissions). */
    public boolean mcpAllowCommands = true;

    /** Allow the agent to ask the mod's own AI to build, which spends your provider's credit. */
    public boolean mcpAllowAiBuild = true;

    /** Blocks the server refuses to place, whatever the model asks for. */
    public Set<String> blacklist = new LinkedHashSet<>(Set.of(
            "minecraft:bedrock",
            "minecraft:command_block",
            "minecraft:chain_command_block",
            "minecraft:repeating_command_block",
            "minecraft:structure_block",
            "minecraft:jigsaw",
            "minecraft:barrier",
            "minecraft:light",
            "minecraft:end_portal",
            "minecraft:end_portal_frame",
            "minecraft:nether_portal"));

    private static Map<String, ProviderSettings> defaultProviders() {
        Map<String, ProviderSettings> map = new LinkedHashMap<>();
        for (Provider provider : Provider.values()) {
            map.put(provider.id(), new ProviderSettings(provider.defaultModel()));
        }
        return map;
    }

    /** The selected provider, falling back to Gemini if the id is not recognised. */
    public Provider activeProvider() {
        return Provider.byId(provider).orElse(Provider.GEMINI);
    }

    /** The selected build mode, falling back to auto if the id is not recognised. */
    public BuildMode activeBuildMode() {
        return BuildMode.byId(buildMode).orElse(BuildMode.AUTO);
    }

    /** Settings for one provider, created on demand so a trimmed config still works. */
    public ProviderSettings settingsFor(Provider target) {
        if (providers == null) {
            providers = defaultProviders();
        }
        return providers.computeIfAbsent(target.id(),
                id -> new ProviderSettings(target.defaultModel()));
    }

    /**
     * Fills in anything a hand edited config left out or set nonsensically.
     *
     * @return the same instance, for chaining
     */
    public AiBuildConfig normalise() {
        if (Provider.byId(provider).isEmpty()) {
            provider = Provider.GEMINI.id();
        }
        if (providers == null) {
            providers = defaultProviders();
        } else {
            // Add entries for providers this config predates, so upgrading the mod
            // does not require deleting the file.
            for (Provider known : Provider.values()) {
                providers.computeIfAbsent(known.id(),
                        id -> new ProviderSettings(known.defaultModel()));
            }
        }
        if (claudeCliPath == null || claudeCliPath.isBlank()) {
            claudeCliPath = "claude";
        }
        if (claudeCliExtraArgs == null) {
            claudeCliExtraArgs = new ArrayList<>();
        }
        if (blacklist == null) {
            blacklist = new LinkedHashSet<>();
        }

        temperature = clamp(temperature, 0.0, 2.0);
        maxOutputTokens = (int) clamp(maxOutputTokens, 1024, 1_000_000);
        requestTimeoutSeconds = (int) clamp(requestTimeoutSeconds, 10, 900);
        maxRetries = (int) clamp(maxRetries, 0, 8);
        maxBlocks = (long) clamp(maxBlocks, 1, 5_000_000);
        maxRadius = (int) clamp(maxRadius, 1, 512);
        maxHeight = (int) clamp(maxHeight, 1, 384);
        blocksPerTick = (int) clamp(blocksPerTick, 0, 100_000);
        originOffset = (int) clamp(originOffset, 0, 64);
        cooldownSeconds = (int) clamp(cooldownSeconds, 0, 3600);
        undoHistory = (int) clamp(undoHistory, 0, 100);

        if (BuildMode.byId(buildMode).isEmpty()) {
            buildMode = BuildMode.AUTO.id();
        }
        commandsPerTick = (int) clamp(commandsPerTick, 1, 200);

        sceneRadius = (int) clamp(sceneRadius, 2, 48);
        sceneBelow = (int) clamp(sceneBelow, 0, 64);
        sceneAbove = (int) clamp(sceneAbove, 1, 96);
        lookRange = (int) clamp(lookRange, 4, 512);

        mcpPort = (int) clamp(mcpPort, 1, 65535);
        if (mcpBindAddress == null || mcpBindAddress.isBlank()) {
            mcpBindAddress = "127.0.0.1";
        }
        if (mcpToken == null) {
            mcpToken = "";
        }
        mcpMaxBlocks = (long) clamp(mcpMaxBlocks, 1, 5_000_000);
        mcpMaxSpan = (int) clamp(mcpMaxSpan, 1, 4096);
        mcpBlocksPerStep = (int) clamp(mcpBlocksPerStep, 0, 1_000_000);

        controlPort = (int) clamp(controlPort, 1, 65535);
        if (controlBindAddress == null || controlBindAddress.isBlank()) {
            controlBindAddress = "127.0.0.1";
        }
        if (controlToken == null) {
            controlToken = "";
        }
        return this;
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
