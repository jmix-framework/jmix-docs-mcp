package io.jmix.ai.mcpdocs.e2e;

import io.jmix.ai.mcpdocs.watchdog.ProcessTerminator;
import io.jmix.ai.mcpdocs.watchdog.SelfProbeWatchdog;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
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
        // long enough that a probe slowed down by the rest of the suite does not count as a failure
        "mcp.watchdog.timeout=3s",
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

        // Fill Tomcat's connection limit with SSE streams whose clients then leave. Each stream holds its connection
        // until the server's next keep-alive write (30s), in CLOSE-WAIT: the leak a restart fixes. On Linux the
        // watchdog sees the CLOSE-WAIT sockets; elsewhere their number is unknown, which it treats the same way
        for (int i = 0; i < 3; i++) {
            Socket socket = new Socket("localhost", port);
            socket.getOutputStream().write("GET /sse HTTP/1.1\r\nHost: localhost\r\nAccept: text/event-stream\r\n\r\n"
                    .getBytes(StandardCharsets.US_ASCII));
            assertThat(readStatusLine(socket)).startsWith("HTTP/1.1 200");
            socket.shutdownOutput(); // FIN: the server side goes to CLOSE-WAIT
            socket.close();
        }

        ArgumentCaptor<Runnable> diagnostics = ArgumentCaptor.forClass(Runnable.class);
        // two probes that time out after 3s each
        verify(terminator, timeout(15_000)).terminate(diagnostics.capture());

        // The diagnostics log the reason and the thread dump in parts small enough for Loki (256 KB per line)
        List<ILoggingEvent> logged = logsOf(SelfProbeWatchdog.class, diagnostics.getValue());
        assertThat(logged.getFirst().getFormattedMessage()).contains("Exiting with code 2").contains("Thread dump follows");
        List<String> parts = logged.stream().skip(1).map(ILoggingEvent::getFormattedMessage).toList();
        assertThat(parts).isNotEmpty().allSatisfy(part ->
                assertThat(part).startsWith("Watchdog: thread dump part ").hasSizeLessThan(128 * 1024));
        assertThat(String.join("", parts)).contains("\"mcp-watchdog\"");
    }

    /** Runs {@code action} and returns what it logged through {@code loggerOf}'s logger. */
    private static List<ILoggingEvent> logsOf(Class<?> loggerOf, Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(loggerOf);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
        } finally {
            logger.detachAppender(appender);
        }
        return appender.list;
    }

    /** Reads the status line, so that the stream is open before the client leaves. */
    private static String readStatusLine(Socket socket) throws java.io.IOException {
        socket.setSoTimeout(5_000);
        java.io.InputStream in = socket.getInputStream();
        StringBuilder line = new StringBuilder();
        int b;
        while ((b = in.read()) >= 0 && b != '\n') {
            if (b != '\r') {
                line.append((char) b);
            }
        }
        return line.toString();
    }
}
