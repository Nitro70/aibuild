package dev.nitro.aibuild.core.mcp;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Drives the server over real HTTP, the way Claude Code does. */
class McpServerTest {

    private McpServer server;
    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void start() throws Exception {
        McpServer.Tool echo = new McpServer.Tool("echo", "Echo", "Says it back",
                McpServer.schema().string("text", "what to say").required("text").build(), true,
                args -> McpServer.ToolResult.text("you said " + args.get("text").getAsString()));
        McpServer.Tool fail = new McpServer.Tool("fail", "Fail", "Always refuses",
                McpServer.schema().build(), false,
                args -> {
                    throw new McpServer.ToolException("nope, and here is why");
                });
        server = new McpServer("test", "1.0", "be nice", List.of(echo, fail));
        server.start("127.0.0.1", 0, "");
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    private HttpResponse<String> post(String body, String origin) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/mcp"))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (origin != null) {
            request.header("Origin", origin);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonObject rpc(String method, String params) throws Exception {
        HttpResponse<String> response = post("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method
                + "\",\"params\":" + params + "}", null);
        assertEquals(200, response.statusCode(), response.body());
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    @Test
    void initializeAgreesOnTheClientsProtocol() throws Exception {
        JsonObject result = rpc("initialize",
                "{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},\"clientInfo\":{\"name\":\"t\",\"version\":\"1\"}}")
                .getAsJsonObject("result");
        assertEquals("2025-03-26", result.get("protocolVersion").getAsString());
        assertEquals("test", result.getAsJsonObject("serverInfo").get("name").getAsString());
        assertTrue(result.getAsJsonObject("capabilities").has("tools"));
        assertEquals("be nice", result.get("instructions").getAsString());
    }

    @Test
    void notificationsGetAnEmpty202() throws Exception {
        HttpResponse<String> response = post("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}", null);
        assertEquals(202, response.statusCode());
        assertEquals("", response.body());
    }

    @Test
    void listsAndCallsTools() throws Exception {
        JsonObject list = rpc("tools/list", "{}").getAsJsonObject("result");
        assertEquals(2, list.getAsJsonArray("tools").size());
        JsonObject first = list.getAsJsonArray("tools").get(0).getAsJsonObject();
        assertEquals("echo", first.get("name").getAsString());
        assertTrue(first.getAsJsonObject("annotations").get("readOnlyHint").getAsBoolean());

        JsonObject called = rpc("tools/call", "{\"name\":\"echo\",\"arguments\":{\"text\":\"hi\"}}")
                .getAsJsonObject("result");
        assertFalse(called.get("isError").getAsBoolean());
        assertEquals("you said hi", called.getAsJsonArray("content").get(0).getAsJsonObject()
                .get("text").getAsString());
    }

    @Test
    void aRefusingToolIsAnErrorResultNotAProtocolError() throws Exception {
        JsonObject called = rpc("tools/call", "{\"name\":\"fail\",\"arguments\":{}}").getAsJsonObject("result");
        assertTrue(called.get("isError").getAsBoolean());
        assertTrue(called.toString().contains("nope, and here is why"));
    }

    @Test
    void unknownToolsAndMethodsAreProtocolErrors() throws Exception {
        assertEquals(-32602, rpc("tools/call", "{\"name\":\"nosuch\"}").getAsJsonObject("error").get("code").getAsInt());
        assertEquals(-32601, rpc("resources/list", "{}").getAsJsonObject("error").get("code").getAsInt());
    }

    @Test
    void webPagesAreTurnedAway() throws Exception {
        HttpResponse<String> evil = post("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}", "https://evil.example");
        assertEquals(403, evil.statusCode());

        HttpResponse<String> local = post("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}", "http://localhost:3000");
        assertEquals(200, local.statusCode());
    }

    @Test
    void plainTextBodiesAreRefused() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/mcp"))
                .header("Content-Type", "text/plain")
                .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}"))
                .build();
        assertEquals(415, http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    @Test
    void getIsDeclined() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/mcp"))
                .GET().build();
        assertEquals(405, http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    @Test
    void batchesAreAnsweredTogether() throws Exception {
        HttpResponse<String> response = post("[{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"},"
                + "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"},"
                + "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ping\"}]", null);
        assertEquals(200, response.statusCode());
        assertEquals(2, JsonParser.parseString(response.body()).getAsJsonArray().size());
    }

    @Test
    void aTokenIsDemandedWhenSet() throws Exception {
        McpServer guarded = new McpServer("t", "1", "", List.of());
        guarded.start("127.0.0.1", 0, "s3cret");
        try {
            HttpRequest bare = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + guarded.port() + "/mcp"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}"))
                    .build();
            assertEquals(403, http.send(bare, HttpResponse.BodyHandlers.ofString()).statusCode());

            HttpRequest withToken = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + guarded.port() + "/mcp"))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer s3cret")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}"))
                    .build();
            assertEquals(200, http.send(withToken, HttpResponse.BodyHandlers.ofString()).statusCode());
        } finally {
            guarded.stop();
        }
    }

    @Test
    void refusesToListenBeyondLoopbackWithoutAToken() {
        McpServer open = new McpServer("t", "1", "", List.of());
        assertThrows(IllegalStateException.class, () -> open.start("0.0.0.0", 0, ""));
    }

    @Test
    void hostHeaderCheckAcceptsOnlyThisMachine() {
        assertTrue(McpServer.isLocalHost("127.0.0.1:25586"));
        assertTrue(McpServer.isLocalHost("localhost"));
        assertTrue(McpServer.isLocalHost("[::1]:25586"));
        assertFalse(McpServer.isLocalHost("attacker.example:25586"));
        assertFalse(McpServer.isLocalUrl("http://127.0.0.1.attacker.example"));
    }
}
