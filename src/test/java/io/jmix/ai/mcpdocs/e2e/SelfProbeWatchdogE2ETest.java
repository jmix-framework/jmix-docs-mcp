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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

/**
 * The watchdog leaves a healthy server alone and restarts one whose connection limit is used up by leaked streams.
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
    void restartsServerWhoseConnectionsAreLeaked() throws Exception {
        // Healthy: several probes pass
        Thread.sleep(1_500);
        verify(terminator, never()).terminate(any());

        // Fill Tomcat's connection limit with SSE streams whose clients then vanish. The server notices only on its
        // next keep-alive write (30s), so until then the connections stay counted, in CLOSE-WAIT: the leak a restart
        // fixes
        for (int i = 0; i < 3; i++) {
            Socket socket = new Socket("localhost", port);
            socket.getOutputStream().write("GET /sse HTTP/1.1\r\nHost: localhost\r\nAccept: text/event-stream\r\n\r\n"
                    .getBytes(StandardCharsets.US_ASCII));
            readResponseStart(socket);
            socket.close();
        }

        verify(terminator, timeout(10_000)).terminate(any());
    }

    /** Waits until the stream has started, so that closing the socket leaves an open stream behind. */
    private static void readResponseStart(Socket socket) throws java.io.IOException {
        socket.setSoTimeout(5_000);
        java.io.InputStream in = socket.getInputStream();
        byte[] start = new byte[12];
        int read = 0;
        while (read < start.length) {
            int n = in.read(start, read, start.length - read);
            if (n < 0) {
                break;
            }
            read += n;
        }
        // drain what is already there, so that close() sends FIN rather than RST
        in.skip(in.available());
    }
}
