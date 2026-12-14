package io.jmix.ai.mcpdocs.e2e;

import io.jmix.ai.mcpdocs.search.DocsBackendClient;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientSseClientTransport;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/** The server on a random port with the backend mocked, and MCP clients of the SDK for both transports. */
public abstract class BaseE2ETest {

    protected static final String TOOL = "search-jmix-docs";
    protected static final String SEARCH_RESULT =
            "[{\"id\":\"doc-1\",\"title\":\"DataGrid Component\",\"source\":\"https://docs.jmix.io/jmix/flow-ui/vc/components/dataGrid.html\",\"content\":\"DataGrid displays tabular data.\"}]";

    protected static final HttpClient HTTP = HttpClient.newHttpClient();

    @LocalServerPort
    protected int port;

    @MockitoBean
    protected DocsBackendClient backend;

    @BeforeEach
    void backendAnswers() {
        when(backend.search(anyString(), any())).thenReturn(SEARCH_RESULT);
    }

    /** An initialized client of the Streamable HTTP transport ({@code /mcp}). */
    protected McpSyncClient streamableClient() {
        return initialized(McpClient.sync(HttpClientStreamableHttpTransport.builder(baseUrl()).endpoint("/mcp").build()));
    }

    /** An initialized client of the legacy SSE transport ({@code /sse}, {@code /message}). */
    protected McpSyncClient sseClient() {
        return initialized(McpClient.sync(HttpClientSseClientTransport.builder(baseUrl()).sseEndpoint("/sse").build()));
    }

    protected static McpSchema.CallToolResult search(McpSyncClient client, String query) {
        return search(client, Map.of("queryText", query));
    }

    protected static McpSchema.CallToolResult search(McpSyncClient client, Map<String, Object> arguments) {
        return client.callTool(new McpSchema.CallToolRequest(TOOL, arguments));
    }

    /** The text of a tool result: the snippets, or the message of an error result. */
    protected static String text(McpSchema.CallToolResult result) {
        return ((McpSchema.TextContent) result.content().getFirst()).text();
    }

    /**
     * Starts a Streamable HTTP session over plain HTTP and returns its id, for tests of the wire protocol itself
     * (the SDK client hides the session and re-initializes on its own).
     */
    protected String rawSession() throws Exception {
        HttpResponse<String> initialized = rawPost(null, """
                {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26",\
                "capabilities":{},"clientInfo":{"name":"test","version":"1"}}}""");
        String sessionId = initialized.headers().firstValue("Mcp-Session-Id").orElseThrow();
        rawPost(sessionId, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
        return sessionId;
    }

    /** A JSON-RPC message to {@code /mcp} over plain HTTP. */
    protected HttpResponse<String> rawPost(String sessionId, String json) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(baseUrl() + "/mcp"))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(json));
        if (sessionId != null) {
            request.header("Mcp-Session-Id", sessionId);
        }
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    protected String baseUrl() {
        return "http://localhost:" + port;
    }

    private static McpSyncClient initialized(McpClient.SyncSpec spec) {
        McpSyncClient client = spec.requestTimeout(Duration.ofSeconds(30)).build();
        client.initialize();
        return client;
    }
}
