package dev.nitro.aibuild.core.mcp;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * A Model Context Protocol server over Streamable HTTP, small enough to live
 * inside a mod.
 *
 * <p>Answers JSON-RPC posted to {@code /mcp} with a plain JSON response, which the
 * specification allows in place of an event stream, and declines the optional
 * GET stream with 405. That is all an agent such as Claude Code needs to list
 * and call tools.
 *
 * <p>Anything that reaches this port can change the world, so it is careful about
 * who that can be. It binds to loopback unless told otherwise and refuses to bind
 * anywhere else without a token. It rejects any request carrying a browser
 * {@code Origin} that is not local and any {@code Host} that is not this machine,
 * which stops a web page from reaching it, directly or through DNS rebinding. It
 * insists on a JSON content type, which a page cannot send cross origin without a
 * preflight this server never approves.
 */
public final class McpServer {

    /** The newest protocol revision this server knows. Older ones are echoed back. */
    public static final String LATEST_PROTOCOL = "2025-06-18";

    private static final int MAX_BODY_BYTES = 16 * 1024 * 1024;

    /** Does the work for one tool. Runs on an HTTP worker thread, never the game thread. */
    @FunctionalInterface
    public interface Handler {
        ToolResult call(JsonObject arguments) throws Exception;
    }

    /**
     * @param readOnly    true when calling it changes nothing, so a client may allow it freely
     * @param inputSchema a JSON Schema object for the arguments
     */
    public record Tool(String name, String title, String description, JsonObject inputSchema,
                       boolean readOnly, Handler handler) {}

    /** One piece of a tool's answer. */
    public record Content(String type, String text, String data, String mimeType) {
        public static Content text(String text) {
            return new Content("text", text, null, null);
        }

        public static Content image(byte[] bytes, String mimeType) {
            return new Content("image", null, Base64.getEncoder().encodeToString(bytes), mimeType);
        }

        JsonObject toJson() {
            JsonObject out = new JsonObject();
            out.addProperty("type", type);
            if (text != null) {
                out.addProperty("text", text);
            }
            if (data != null) {
                out.addProperty("data", data);
                out.addProperty("mimeType", mimeType);
            }
            return out;
        }
    }

    public record ToolResult(List<Content> content, boolean isError) {
        public static ToolResult text(String text) {
            return new ToolResult(List.of(Content.text(text)), false);
        }

        public static ToolResult error(String text) {
            return new ToolResult(List.of(Content.text(text)), true);
        }
    }

    /** Thrown by a handler for a problem the caller should read, not a crash. */
    public static final class ToolException extends Exception {
        public ToolException(String message) {
            super(message);
        }
    }

    private final String name;
    private final String version;
    private final String instructions;
    private final Map<String, Tool> tools = new LinkedHashMap<>();
    private final Gson gson = new Gson();

    private HttpServer http;
    private ExecutorService workers;
    private String token = "";
    private int boundPort = -1;
    private Consumer<String> errorLog = message -> {};

    public McpServer(String name, String version, String instructions, List<Tool> toolList) {
        this.name = name;
        this.version = version;
        this.instructions = instructions;
        for (Tool tool : toolList) {
            tools.put(tool.name(), tool);
        }
    }

    public McpServer onError(Consumer<String> log) {
        this.errorLog = log;
        return this;
    }

    // ------------------------------------------------------------- lifecycle

    /**
     * @param port 0 picks a free port, which the tests use
     * @throws IOException          when the port cannot be opened, usually because it is taken
     * @throws IllegalStateException when asked to bind beyond loopback with no token
     */
    public synchronized void start(String bindAddress, int port, String token) throws IOException {
        if (http != null) {
            return;
        }
        this.token = token == null ? "" : token;
        InetAddress address = InetAddress.getByName(bindAddress);
        if (!address.isLoopbackAddress() && this.token.isBlank()) {
            throw new IllegalStateException("refusing to open the MCP port on " + bindAddress
                    + " without a token. Set mcpToken, or bind to 127.0.0.1.");
        }

        HttpServer server = HttpServer.create(new InetSocketAddress(address, port), 16);
        workers = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "aibuild-mcp");
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(workers);
        server.createContext("/", this::exchange);
        server.start();
        http = server;
        boundPort = server.getAddress().getPort();
    }

    public synchronized void stop() {
        if (http != null) {
            http.stop(0);
            http = null;
        }
        if (workers != null) {
            workers.shutdownNow();
            workers = null;
        }
        boundPort = -1;
    }

    public synchronized boolean isRunning() {
        return http != null;
    }

    public int port() {
        return boundPort;
    }

    // ------------------------------------------------------------------ HTTP

    private void exchange(HttpExchange exchange) throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getPath();
            if (!path.equals("/mcp") && !path.equals("/mcp/") && !path.equals("/")) {
                send(exchange, 404, "text/plain", "Not found. The MCP endpoint is /mcp");
                return;
            }
            String refusal = refuse(exchange);
            if (refusal != null) {
                send(exchange, 403, "text/plain", refusal);
                return;
            }

            String method = exchange.getRequestMethod().toUpperCase(Locale.ROOT);
            if (!method.equals("POST")) {
                // No server initiated stream on GET, and no sessions to DELETE.
                exchange.getResponseHeaders().add("Allow", "POST");
                send(exchange, 405, "text/plain", "Only POST is supported here.");
                return;
            }

            String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
            if (contentType == null || !contentType.toLowerCase(Locale.ROOT).contains("application/json")) {
                send(exchange, 415, "text/plain", "Send JSON-RPC as application/json.");
                return;
            }

            JsonElement body;
            try {
                body = JsonParser.parseString(readBody(exchange.getRequestBody()));
            } catch (RuntimeException e) {
                send(exchange, 400, "application/json", gson.toJson(rpcError(nullId(), -32700,
                        "parse error: " + e.getMessage())));
                return;
            }

            JsonElement reply;
            if (body.isJsonArray()) {
                JsonArray replies = new JsonArray();
                for (JsonElement item : body.getAsJsonArray()) {
                    JsonObject one = item.isJsonObject() ? handle(item.getAsJsonObject())
                            : rpcError(nullId(), -32600, "each batch entry must be an object");
                    if (one != null) {
                        replies.add(one);
                    }
                }
                reply = replies.isEmpty() ? null : replies;
            } else if (body.isJsonObject()) {
                reply = handle(body.getAsJsonObject());
            } else {
                reply = rpcError(nullId(), -32600, "expected a JSON-RPC object");
            }

            if (reply == null) {
                // Notifications and responses get an empty 202.
                exchange.sendResponseHeaders(202, -1);
                return;
            }
            send(exchange, 200, "application/json", gson.toJson(reply));
        } catch (IOException e) {
            throw e;
        } catch (RuntimeException e) {
            errorLog.accept("MCP request failed: " + e);
            try {
                send(exchange, 500, "text/plain", "internal error: " + e.getMessage());
            } catch (IOException ignored) {
                // The client has gone; nothing to tell.
            }
        }
    }

    /** @return why this request is refused, or null to let it through */
    private String refuse(HttpExchange exchange) {
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        if (origin != null && !origin.isBlank() && !origin.equals("null") && !isLocalUrl(origin)) {
            return "Requests from web pages are not accepted.";
        }

        InetAddress bound = exchange.getLocalAddress().getAddress();
        if (bound.isLoopbackAddress()) {
            String host = exchange.getRequestHeaders().getFirst("Host");
            if (host != null && !isLocalHost(host)) {
                return "Unexpected Host header.";
            }
        }

        if (!token.isBlank()) {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            String expected = "Bearer " + token;
            if (auth == null || !MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.UTF_8), auth.getBytes(StandardCharsets.UTF_8))) {
                return "Missing or wrong bearer token.";
            }
        }
        return null;
    }

    static boolean isLocalUrl(String origin) {
        String lower = origin.toLowerCase(Locale.ROOT);
        int scheme = lower.indexOf("://");
        if (scheme < 0) {
            return false;
        }
        return isLocalHost(lower.substring(scheme + 3));
    }

    /** {@code localhost}, {@code 127.0.0.1} or {@code [::1]}, with or without a port. */
    static boolean isLocalHost(String hostHeader) {
        String host = hostHeader.trim().toLowerCase(Locale.ROOT);
        int slash = host.indexOf('/');
        if (slash >= 0) {
            host = host.substring(0, slash);
        }
        if (host.startsWith("[")) {
            int close = host.indexOf(']');
            host = close > 0 ? host.substring(1, close) : host;
        } else {
            int colon = host.lastIndexOf(':');
            if (colon >= 0) {
                host = host.substring(0, colon);
            }
        }
        return host.equals("localhost") || host.equals("127.0.0.1") || host.equals("::1");
    }

    private static String readBody(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(1024);
        byte[] chunk = new byte[8192];
        int read;
        while ((read = in.read(chunk)) != -1) {
            buffer.write(chunk, 0, read);
            if (buffer.size() > MAX_BODY_BYTES) {
                throw new IOException("request body over " + MAX_BODY_BYTES + " bytes");
            }
        }
        return buffer.toString(StandardCharsets.UTF_8);
    }

    private static void send(HttpExchange exchange, int status, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", type + "; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    // -------------------------------------------------------------- JSON-RPC

    /**
     * Handles one JSON-RPC message.
     *
     * @return the response, or null for a notification
     */
    public JsonObject handle(JsonObject request) {
        JsonElement id = request.get("id");
        String method = request.has("method") && request.get("method").isJsonPrimitive()
                ? request.get("method").getAsString() : null;

        if (method == null) {
            // A response to something we never sent, or junk. Nothing to answer.
            return id == null ? null : rpcError(id, -32600, "missing method");
        }
        if (id == null || id.isJsonNull()) {
            return null;
        }

        JsonObject params = request.has("params") && request.get("params").isJsonObject()
                ? request.getAsJsonObject("params") : new JsonObject();

        return switch (method) {
            case "initialize" -> rpcResult(id, initialize(params));
            case "ping" -> rpcResult(id, new JsonObject());
            case "tools/list" -> rpcResult(id, listTools());
            case "tools/call" -> callTool(id, params);
            default -> rpcError(id, -32601, "method not found: " + method);
        };
    }

    private JsonObject initialize(JsonObject params) {
        String asked = params.has("protocolVersion") ? params.get("protocolVersion").getAsString() : "";
        // Everything used here exists in every published revision, so agreeing to the
        // client's own revision is safe and saves a renegotiation.
        String agreed = asked.matches("\\d{4}-\\d{2}-\\d{2}") ? asked : LATEST_PROTOCOL;

        JsonObject toolsCap = new JsonObject();
        toolsCap.addProperty("listChanged", false);
        JsonObject capabilities = new JsonObject();
        capabilities.add("tools", toolsCap);

        JsonObject info = new JsonObject();
        info.addProperty("name", name);
        info.addProperty("version", version);

        JsonObject result = new JsonObject();
        result.addProperty("protocolVersion", agreed);
        result.add("capabilities", capabilities);
        result.add("serverInfo", info);
        if (instructions != null && !instructions.isBlank()) {
            result.addProperty("instructions", instructions);
        }
        return result;
    }

    private JsonObject listTools() {
        JsonArray list = new JsonArray();
        for (Tool tool : tools.values()) {
            JsonObject entry = new JsonObject();
            entry.addProperty("name", tool.name());
            entry.addProperty("title", tool.title());
            entry.addProperty("description", tool.description());
            entry.add("inputSchema", tool.inputSchema());
            JsonObject annotations = new JsonObject();
            annotations.addProperty("title", tool.title());
            annotations.addProperty("readOnlyHint", tool.readOnly());
            annotations.addProperty("openWorldHint", false);
            if (!tool.readOnly()) {
                annotations.addProperty("destructiveHint", true);
            }
            entry.add("annotations", annotations);
            list.add(entry);
        }
        JsonObject result = new JsonObject();
        result.add("tools", list);
        return result;
    }

    private JsonObject callTool(JsonElement id, JsonObject params) {
        String toolName = params.has("name") ? params.get("name").getAsString() : "";
        Tool tool = tools.get(toolName);
        if (tool == null) {
            return rpcError(id, -32602, "unknown tool: " + toolName);
        }
        JsonObject arguments = params.has("arguments") && params.get("arguments").isJsonObject()
                ? params.getAsJsonObject("arguments") : new JsonObject();

        ToolResult result;
        try {
            result = tool.handler().call(arguments);
        } catch (ToolException | IllegalArgumentException | IllegalStateException e) {
            result = ToolResult.error(e.getMessage());
        } catch (Exception e) {
            errorLog.accept("MCP tool " + toolName + " failed: " + e);
            String message = e.getMessage() == null ? e.toString() : e.getMessage();
            result = ToolResult.error(toolName + " failed: " + message);
        }

        JsonArray content = new JsonArray();
        for (Content piece : result.content()) {
            content.add(piece.toJson());
        }
        JsonObject out = new JsonObject();
        out.add("content", content);
        out.addProperty("isError", result.isError());
        return rpcResult(id, out);
    }

    private static JsonObject rpcResult(JsonElement id, JsonObject result) {
        JsonObject out = new JsonObject();
        out.addProperty("jsonrpc", "2.0");
        out.add("id", id);
        out.add("result", result);
        return out;
    }

    private static JsonObject rpcError(JsonElement id, int code, String message) {
        JsonObject error = new JsonObject();
        error.addProperty("code", code);
        error.addProperty("message", message);
        JsonObject out = new JsonObject();
        out.addProperty("jsonrpc", "2.0");
        out.add("id", id);
        out.add("error", error);
        return out;
    }

    private static JsonElement nullId() {
        return com.google.gson.JsonNull.INSTANCE;
    }

    // --------------------------------------------------------- schema helpers

    /** Starts a JSON Schema object for a tool's arguments. */
    public static SchemaBuilder schema() {
        return new SchemaBuilder();
    }

    /** Small builder, because hand written nested JsonObjects for twelve tools are unreadable. */
    public static final class SchemaBuilder {
        private final JsonObject properties = new JsonObject();
        private final List<String> required = new ArrayList<>();

        public SchemaBuilder integer(String name, String description) {
            return prop(name, "integer", description);
        }

        public SchemaBuilder number(String name, String description) {
            return prop(name, "number", description);
        }

        public SchemaBuilder string(String name, String description) {
            return prop(name, "string", description);
        }

        public SchemaBuilder bool(String name, String description) {
            return prop(name, "boolean", description);
        }

        public SchemaBuilder oneOf(String name, String description, String... values) {
            JsonObject field = field("string", description);
            JsonArray options = new JsonArray();
            for (String value : values) {
                options.add(new JsonPrimitive(value));
            }
            field.add("enum", options);
            properties.add(name, field);
            return this;
        }

        public SchemaBuilder raw(String name, JsonObject schema) {
            properties.add(name, schema);
            return this;
        }

        public SchemaBuilder required(String... names) {
            required.addAll(List.of(names));
            return this;
        }

        private SchemaBuilder prop(String name, String type, String description) {
            properties.add(name, field(type, description));
            return this;
        }

        private static JsonObject field(String type, String description) {
            JsonObject field = new JsonObject();
            field.addProperty("type", type);
            field.addProperty("description", description);
            return field;
        }

        public JsonObject build() {
            JsonObject root = new JsonObject();
            root.addProperty("type", "object");
            root.add("properties", properties);
            if (!required.isEmpty()) {
                JsonArray names = new JsonArray();
                required.forEach(names::add);
                root.add("required", names);
            }
            return root;
        }
    }
}
