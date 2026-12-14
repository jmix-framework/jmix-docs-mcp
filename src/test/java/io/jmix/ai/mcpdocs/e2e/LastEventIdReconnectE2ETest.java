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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A client reconnecting {@code GET /mcp} with {@code Last-Event-ID} (as TypeScript MCP clients do) gets
 * a working listening stream instead of a request that hangs with no response.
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
    void reconnectWithLastEventIdGetsPingedListeningStream() throws Exception {
        try (McpTestClient client = newTestClient()) {
            client.connect();

            HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/mcp"))
                    .header("Accept", "text/event-stream")
                    .header("Mcp-Session-Id", client.getSessionId())
                    .header("Last-Event-ID", client.getSessionId() + "_1")
                    .GET()
                    .build();

            // Without the fix the server sends no response headers at all
            HttpResponse<InputStream> response = httpClient
                    .sendAsync(request, HttpResponse.BodyHandlers.ofInputStream())
                    .get(5, TimeUnit.SECONDS);
            assertThat(response.statusCode()).isEqualTo(200);

            try (InputStream body = response.body()) {
                String pingLine = CompletableFuture.supplyAsync(() -> readLineContaining(body, "\"ping\""))
                        .get(10, TimeUnit.SECONDS);
                assertThat(pingLine).startsWith("data:");
            }

            assertThat(client.listTools().hasResult()).isTrue();
        }
    }

    private static String readLineContaining(InputStream body, String text) {
        BufferedReader reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8));
        try {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.contains(text)) {
                    return line;
                }
            }
            throw new IllegalStateException("Stream ended without a line containing " + text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
