package io.jmix.ai.mcpdocs.e2e;

import io.modelcontextprotocol.client.McpSyncClient;
import io.jmix.ai.mcpdocs.watchdog.ProcessTerminator;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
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
        // long enough that a probe slowed down by the rest of the suite does not fail before the threads are busy
        "mcp.watchdog.timeout=2s",
        "mcp.watchdog.failure-threshold=2",
        "mcp.watchdog.overload-grace=6s"
})
class WatchdogBusyThreadsE2ETest extends BaseE2ETest {

    @MockitoBean
    private ProcessTerminator terminator;

    @Test
    void waitsForGraceWhileAllThreadsAreBusy() throws Exception {
        List<McpSyncClient> clients = List.of(streamableClient(), streamableClient());
        when(backend.search(anyString(), any())).thenAnswer(invocation -> {
            Thread.sleep(15_000); // a hung backend
            return SEARCH_RESULT;
        });

        // Both request threads now wait for the backend
        List<CompletableFuture<?>> calls = new ArrayList<>();
        for (McpSyncClient client : clients) {
            calls.add(CompletableFuture.runAsync(() -> search(client, "entity")));
        }
        try {
            // Probes wait 2s for a thread and fail: the second failure, at about 5s, passes the threshold, but the
            // 6s grace from the first failure has not run out
            Thread.sleep(5_500);
            verify(terminator, never()).terminate(any());

            // The threads stay busy past the grace (about 8.5s): now it restarts
            verify(terminator, timeout(8_000)).terminate(any());
        } finally {
            CompletableFuture.allOf(calls.toArray(CompletableFuture[]::new)).join();
            clients.forEach(McpSyncClient::close);
        }
    }
}
