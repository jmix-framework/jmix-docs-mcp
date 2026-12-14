package io.jmix.ai.mcpdocs.e2e;

import io.jmix.ai.mcpdocs.util.data.MockMcpResponseProvider;
import io.jmix.ai.mcpdocs.util.mcp.McpTestClient;
import io.jmix.ai.mcpdocs.watchdog.ProcessTerminator;
import io.jmix.ai.mcpdocs.watchdog.SelfProbeWatchdog;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * When every request thread is busy with tool calls waiting for a slow backend, the watchdog does not restart at
 * once: a restart would not fix the backend, only drop every session. It restarts only if that lasts the grace.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "rate-limit.ip.capacity=20",
        "server.tomcat.threads.max=2",
        "server.tomcat.threads.min-spare=1",
        "mcp.watchdog.enabled=true",
        "mcp.watchdog.initial-delay=500ms",
        "mcp.watchdog.interval=200ms",
        "mcp.watchdog.timeout=500ms",
        "mcp.watchdog.failure-threshold=2",
        "mcp.watchdog.busy-threads-grace=3s"
})
class WatchdogBusyThreadsE2ETest extends BaseE2ETest {

    @MockitoBean
    private ProcessTerminator terminator;

    @Test
    void waitsForGraceWhileAllThreadsAreBusy() throws Exception {
        List<McpTestClient> clients = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            McpTestClient client = newTestClient();
            client.connect();
            clients.add(client);
        }
        when(searchService.search(anyString(), any())).thenAnswer(invocation -> {
            Thread.sleep(10_000); // a hung backend
            return MockMcpResponseProvider.JMIX_DOCS_SEARCH_RESPONSE;
        });

        // Both request threads now wait for the backend
        List<CompletableFuture<?>> calls = new ArrayList<>();
        for (McpTestClient client : clients) {
            calls.add(CompletableFuture.runAsync(() -> {
                try {
                    client.callTool("search-jmix-docs", Map.of("queryText", "entity"));
                } catch (Exception e) {
                    // the call outcome does not matter here
                }
            }));
        }
        try {
            // Probes fail from about 0.7s on; past the threshold, but within the 3s grace
            Thread.sleep(2_000);
            verify(terminator, never()).terminate(anyInt(), any());

            // The threads stay busy past the grace: now it restarts
            verify(terminator, timeout(6_000)).terminate(eq(SelfProbeWatchdog.EXIT_CODE), any());
        } finally {
            CompletableFuture.allOf(calls.toArray(CompletableFuture[]::new)).join();
            clients.forEach(McpTestClient::close);
        }
    }
}
