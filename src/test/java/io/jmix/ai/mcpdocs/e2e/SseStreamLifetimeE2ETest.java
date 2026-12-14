package io.jmix.ai.mcpdocs.e2e;

import io.jmix.ai.mcpdocs.util.mcp.McpSseTestClient;
import io.jmix.ai.mcpdocs.util.mcp.McpTestClient;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The GET /mcp listening stream is closed by the server after its max lifetime with a clean end of
 * stream, the session survives it, and the legacy /sse stream stays unbounded by default.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "rate-limit.ip.capacity=20",
        "spring.ai.mcp.server.streamable-http.keep-alive-interval=1s",
        "mcp.server.sse-compat.keep-alive-interval=1s",
        "mcp.server.streamable-http.listening-stream-max-lifetime=3s"
})
class SseStreamLifetimeE2ETest extends BaseE2ETest {

    private final HttpClient httpClient = HttpClient.newHttpClient();

    @Test
    void listeningStreamEndsCleanlyAfterMaxLifetimeAndSessionSurvives() throws Exception {
        try (McpTestClient client = newTestClient()) {
            client.connect();

            long start = System.nanoTime();
            HttpResponse<InputStream> response = openListeningStream(client.getSessionId());
            try (InputStream body = response.body()) {
                // returns once the server ends the stream; bounded so a regression fails instead of hanging
                CompletableFuture.runAsync(() -> {
                    try {
                        body.readAllBytes();
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                }).get(15, TimeUnit.SECONDS);
            }
            Duration openFor = Duration.ofNanos(System.nanoTime() - start);

            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(openFor).isBetween(Duration.ofSeconds(2), Duration.ofSeconds(10));

            // The session is not affected: requests work and a new listening stream can be opened
            assertThat(client.listTools().hasResult()).isTrue();
            assertThat(openListeningStream(client.getSessionId()).statusCode()).isEqualTo(200);
        }
    }

    @Test
    void legacySseStreamIsUnboundedByDefault() throws Exception {
        try (McpSseTestClient client = newSseTestClient()) {
            client.connect();

            // Longer than the listening stream lifetime: a closed /sse stream would end its session (404)
            Thread.sleep(5_000);

            assertThat(client.listTools().hasResult()).isTrue();
        }
    }

    private HttpResponse<InputStream> openListeningStream(String sessionId) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/mcp"))
                .header("Accept", "text/event-stream")
                .header("Mcp-Session-Id", sessionId)
                .timeout(Duration.ofSeconds(30))
                .GET()
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
    }
}
