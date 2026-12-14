package io.jmix.ai.mcpdocs.e2e;

import io.jmix.ai.mcpdocs.util.mcp.McpTestClient;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * GET requests with {@code Last-Event-ID}, as TypeScript MCP clients send them, are answered instead of hanging
 * with no response, and do not disturb the client's listening stream.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "rate-limit.ip.capacity=20",
        "spring.ai.mcp.server.streamable-http.keep-alive-interval=1s"
})
class LastEventIdReconnectE2ETest extends BaseE2ETest {

    private final HttpClient httpClient = HttpClient.newHttpClient();

    @Test
    void listeningStreamReconnectGetsPingedListeningStream() throws Exception {
        try (McpTestClient client = newTestClient()) {
            client.connect();

            // Events on the listening stream have ids of the form <stream id>_<uuid>
            String lastEventId = UUID.randomUUID() + "_" + UUID.randomUUID();
            // Without the filter the server sends no response headers at all
            HttpResponse<InputStream> response = openStream(client.getSessionId(), lastEventId)
                    .get(5, TimeUnit.SECONDS);
            assertThat(response.statusCode()).isEqualTo(200);

            try (BufferedReader body = reader(response)) {
                assertThat(nextPing(body)).startsWith("data:");
            }
            assertThat(client.listTools().hasResult()).isTrue();
        }
    }

    @Test
    void postStreamResumeGets204AndKeepsListeningStream() throws Exception {
        try (McpTestClient client = newTestClient()) {
            client.connect();

            HttpResponse<InputStream> listening = openStream(client.getSessionId(), null).get(5, TimeUnit.SECONDS);
            try (BufferedReader listeningBody = reader(listening)) {
                nextPing(listeningBody);

                // A POST response is sent with the session id as its event id
                HttpResponse<InputStream> resume = openStream(client.getSessionId(), client.getSessionId())
                        .get(5, TimeUnit.SECONDS);
                resume.body().close();
                assertThat(resume.statusCode()).isEqualTo(204);

                // The listening stream was not replaced: it still receives pings
                assertThat(nextPing(listeningBody)).startsWith("data:");
            }
            assertThat(client.listTools().hasResult()).isTrue();
        }
    }

    private CompletableFuture<HttpResponse<InputStream>> openStream(String sessionId, String lastEventId) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/mcp"))
                .header("Accept", "text/event-stream")
                .header("Mcp-Session-Id", sessionId)
                .GET();
        if (lastEventId != null) {
            request.header("Last-Event-ID", lastEventId);
        }
        return httpClient.sendAsync(request.build(), HttpResponse.BodyHandlers.ofInputStream());
    }

    private static BufferedReader reader(HttpResponse<InputStream> response) {
        return new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8));
    }

    /** Reads up to the next ping request, failing if none arrives within 10s (keep-alive is 1s). */
    private static String nextPing(BufferedReader body) throws Exception {
        return CompletableFuture.supplyAsync(() -> {
            try {
                String line;
                while ((line = body.readLine()) != null) {
                    if (line.contains("\"ping\"")) {
                        return line;
                    }
                }
                throw new IllegalStateException("Stream ended without a ping");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }).get(10, TimeUnit.SECONDS);
    }
}
