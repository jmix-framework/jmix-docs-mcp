package io.jmix.ai.mcpdocs.e2e;

import com.sun.net.httpserver.HttpServer;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.search.Search;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A failing backend shows in the metrics: every tool call is counted once, under the right outcome, in
 * {@code mcp.tool.calls}, and backend requests are recorded in {@code http.client.requests}. Unlike the other e2e
 * tests, the search service is real and talks to a fake backend over HTTP.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "rate-limit.ip.capacity=50",
        "jmix.ai.backend.read-timeout=1s"
})
class BackendFailureVisibilityE2ETest {

    private static final String RESULT = "[{\"id\":\"1\",\"title\":\"t\",\"source\":\"s\",\"content\":\"c\"}]";

    private record Reply(int status, String body, long delayMillis, String location) {
        static Reply of(int status, String body) {
            return new Reply(status, body, 0, null);
        }
    }

    private static final AtomicReference<Reply> reply = new AtomicReference<>(Reply.of(200, RESULT));
    private static final HttpServer backend = startBackend();

    @LocalServerPort
    private int port;

    @Autowired
    private MeterRegistry meterRegistry;

    @DynamicPropertySource
    static void backendUrl(DynamicPropertyRegistry registry) {
        registry.add("jmix.ai.backend.url", () -> "http://127.0.0.1:" + backend.getAddress().getPort());
    }

    @AfterAll
    static void stopBackend() {
        backend.stop(0);
    }

    @Test
    void eachToolCallIsCountedOnceUnderItsOutcome() throws Exception {
        try (McpSyncClient client = McpClient.sync(
                HttpClientStreamableHttpTransport.builder("http://localhost:" + port).endpoint("/mcp").build()).build()) {
            client.initialize();

            assertThat(text(searchWith(client, Reply.of(200, RESULT), "success"))).isEqualTo(RESULT);

            assertThat(text(searchWith(client, Reply.of(400, "{\"status\":400,\"message\":\"Unknown Jmix version: 9\"}"),
                    "backend_rejected"))).contains("Unknown Jmix version: 9");

            // A wrong backend URL is the backend's problem, not the client's
            searchWith(client, Reply.of(404, "{\"status\":404}"), "backend_error");
            searchWith(client, new Reply(301, "<html>moved</html>", 0, "https://elsewhere/api/v2/search"),
                    "backend_error");
            searchWith(client, Reply.of(200, ""), "backend_error");
            searchWith(client, Reply.of(200, "<html>maintenance</html>"), "backend_error");

            McpSchema.CallToolResult serverError = searchWith(client,
                    Reply.of(503, "{\"status\":503,\"detail\":\"pool exhausted at Db.java:42\"}"), "backend_error");
            assertThat(text(serverError))
                    .contains("backend failed (HTTP 503")
                    .doesNotContain("rejected", "Db.java");

            McpSchema.CallToolResult slow = searchWith(client, new Reply(200, RESULT, 3_000, null),
                    "backend_unreachable");
            assertThat(text(slow)).contains("did not answer in time");

            backend.stop(0);
            McpSchema.CallToolResult down = searchWith(client, Reply.of(200, RESULT), "backend_unreachable");
            assertThat(text(down))
                    .contains("backend is unavailable")
                    .doesNotContain("127.0.0.1");
        }

        assertThat(meterRegistry.get("http.client.requests").tag("uri", "/api/v2/search").tag("status", "503")
                .timer().count()).isEqualTo(1);
    }

    /** Calls the tool with the given backend reply and checks that exactly that outcome was counted, once. */
    private McpSchema.CallToolResult searchWith(McpSyncClient client, Reply backendReply, String outcome) {
        reply.set(backendReply);
        long totalBefore = toolCalls(null);
        long outcomeBefore = toolCalls(outcome);

        McpSchema.CallToolResult response = client.callTool(
                new McpSchema.CallToolRequest("search-jmix-docs", Map.of("queryText", "entity")));

        assertThat(toolCalls(outcome) - outcomeBefore).as("calls counted as %s", outcome).isEqualTo(1);
        assertThat(toolCalls(null) - totalBefore).as("calls counted in total").isEqualTo(1);
        assertThat(response.isError()).isEqualTo(!"success".equals(outcome));
        return response;
    }

    private static String text(McpSchema.CallToolResult result) {
        return ((McpSchema.TextContent) result.content().getFirst()).text();
    }

    private long toolCalls(String outcome) {
        Search search = meterRegistry.find("mcp.tool.calls").tag("tool", "search-jmix-docs");
        if (outcome != null) {
            search = search.tag("outcome", outcome);
        }
        return search.timers().stream().mapToLong(timer -> timer.count()).sum();
    }

    private static HttpServer startBackend() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/api/v2/search", exchange -> {
                exchange.getRequestBody().readAllBytes();
                Reply current = reply.get();
                try {
                    Thread.sleep(current.delayMillis());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                byte[] body = current.body().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type",
                        current.body().startsWith("<") ? "text/html" : "application/json");
                if (current.location() != null) {
                    exchange.getResponseHeaders().add("Location", current.location());
                }
                exchange.sendResponseHeaders(current.status(), body.length == 0 ? -1 : body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
