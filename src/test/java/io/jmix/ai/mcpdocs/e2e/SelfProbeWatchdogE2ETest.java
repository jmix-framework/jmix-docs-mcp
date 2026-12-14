package io.jmix.ai.mcpdocs.e2e;

import io.jmix.ai.mcpdocs.watchdog.ProcessTerminator;
import io.jmix.ai.mcpdocs.watchdog.SelfProbeWatchdog;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

/**
 * The watchdog leaves a healthy server alone and restarts one that no longer accepts connections, the #12 failure.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "mcp.watchdog.enabled=true",
        "mcp.watchdog.initial-delay=500ms",
        "mcp.watchdog.interval=200ms",
        "mcp.watchdog.timeout=1s",
        "mcp.watchdog.failure-threshold=2",
        "server.tomcat.max-connections=3"
})
class SelfProbeWatchdogE2ETest extends BaseE2ETest {

    @MockitoBean
    private ProcessTerminator terminator;

    @Test
    void restartsServerThatStopsAcceptingConnections() throws Exception {
        // Healthy: several probes pass
        Thread.sleep(1_500);
        verify(terminator, never()).terminate(anyInt(), any());

        // Fill Tomcat's connection limit with SSE streams, as the leaked streams did in #12
        List<Socket> streams = new ArrayList<>();
        try {
            for (int i = 0; i < 3; i++) {
                Socket socket = new Socket("localhost", port);
                socket.getOutputStream().write("GET /sse HTTP/1.1\r\nHost: localhost\r\nAccept: text/event-stream\r\n\r\n"
                        .getBytes(StandardCharsets.US_ASCII));
                streams.add(socket);
            }

            verify(terminator, timeout(10_000)).terminate(eq(SelfProbeWatchdog.EXIT_CODE), any());
        } finally {
            for (Socket stream : streams) {
                stream.close();
            }
        }
    }
}
