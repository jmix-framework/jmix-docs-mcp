package io.jmix.ai.mcpdocs.e2e;

import com.sun.net.httpserver.HttpServer;
import io.jmix.ai.mcpdocs.util.mcp.McpResponse;
import io.jmix.ai.mcpdocs.util.mcp.McpTestClient;
import io.micrometer.core.instrument.MeterRegistry;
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
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A failing backend shows in the metrics: every tool call is counted by outcome in {@code mcp.tool.calls}, and
 * backend requests are recorded in {@code http.client.requests}. Unlike the other e2e tests, the search service is
 * real and talks to a fake backend over HTTP.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
@ActiveProfiles("test")
@TestPropertySource(properties = "rate-limit.ip.capacity=20")
class BackendFailureVisibilityE2ETest {

    private static final AtomicInteger backendStatus = new AtomicInteger(200);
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
    void toolCallsAreCountedByOutcome() throws Exception {
        try (McpTestClient client = new McpTestClient("http://localhost:" + port)) {
            client.connect();

            backendStatus.set(200);
            assertThat(search(client).hasToolError()).isFalse();

            backendStatus.set(400);
            assertThat(search(client).hasToolError()).isTrue();

            backendStatus.set(503);
            assertThat(search(client).hasToolError()).isTrue();

            backend.stop(0);
            McpResponse.ToolCallResponse unreachable = search(client);
            assertThat(unreachable.hasToolError()).isTrue();
            // The client gets a generic text; the backend address stays in the server log
            assertThat(unreachable.getTextContent())
                    .contains("backend is unavailable")
                    .doesNotContain("127.0.0.1");
        }

        assertThat(toolCalls("success")).isEqualTo(1);
        assertThat(toolCalls("backend_rejected")).isEqualTo(1);
        assertThat(toolCalls("backend_error")).isEqualTo(1);
        assertThat(toolCalls("backend_unreachable")).isEqualTo(1);

        assertThat(meterRegistry.get("http.client.requests").tag("uri", "/api/v2/search").tag("status", "503")
                .timer().count()).isEqualTo(1);
    }

    private static McpResponse.ToolCallResponse search(McpTestClient client) throws Exception {
        return client.callTool("search-jmix-docs", Map.of("queryText", "entity"));
    }

    private long toolCalls(String outcome) {
        return meterRegistry.get("mcp.tool.calls").tag("tool", "search-jmix-docs").tag("outcome", outcome)
                .timer().count();
    }

    private static HttpServer startBackend() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/api/v2/search", exchange -> {
                exchange.getRequestBody().readAllBytes();
                int status = backendStatus.get();
                byte[] body = (status == 200 ? "[{\"id\":\"1\",\"title\":\"t\",\"source\":\"s\",\"content\":\"c\"}]"
                        : "{\"status\":" + status + ",\"message\":\"failure " + status + "\"}")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, body.length);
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
