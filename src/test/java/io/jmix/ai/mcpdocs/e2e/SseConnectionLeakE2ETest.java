package io.jmix.ai.mcpdocs.e2e;

import org.apache.coyote.AbstractProtocol;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Regression test for the CLOSE-WAIT leak of #12: SSE streams whose clients are gone must not keep their
 * connections open.
 * <p>
 * MCP transports open SSE streams with no async timeout, and Tomcat does not read from a connection while its
 * async request is in progress. So the server notices a dead client only when it writes to the stream. Without
 * keep-alive nothing is written, and the connection stays open in CLOSE-WAIT forever. Tomcat counts it until
 * {@code maxConnections} is reached and new clients are refused. This test counts Tomcat's connections directly,
 * so it needs no OS tools such as {@code lsof} or {@code ss}.
 * <p>
 * Every stream must be a live SSE stream (200, {@code text/event-stream}, a keep-alive ping received) before its
 * client goes away. A response that had already ended would be released by Tomcat reading the client's close,
 * and the test would pass without keep-alive. Clients are not covered when they vanish without closing
 * (half-open connections) or stay connected but stop reading.
 * <p>
 * The production keep-alive intervals are checked by {@code KeepAliveConfigurationTest}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "spring.ai.mcp.server.streamable-http.keep-alive-interval=1s",
        "mcp.server.sse-compat.keep-alive-interval=1s"
})
class SseConnectionLeakE2ETest extends BaseE2ETest {

    private static final int STREAMS_PER_KIND = 3;
    private static final Pattern SESSION_ID = Pattern.compile("(?im)^mcp-session-id:\\s*(\\S+)");

    @Autowired
    private ServletWebServerApplicationContext context;

    @Test
    void connectionsOfAbortedSseClientsAreReleased() throws Exception {
        long baseline = connectionCount();

        List<SseClient> clients = new ArrayList<>();
        try {
            for (int i = 0; i < STREAMS_PER_KIND; i++) {
                // Legacy SSE stream
                clients.add(new SseClient("GET /sse HTTP/1.1\r\nHost: localhost\r\nAccept: text/event-stream\r\n\r\n"));
                // Streamable HTTP listening stream
                clients.add(new SseClient(listeningStreamRequest(initializeSession(), null)));
                // Listening stream reconnected by a TypeScript client with Last-Event-ID (#16)
                clients.add(new SseClient(listeningStreamRequest(initializeSession(), streamEventId())));
            }

            // A reconnect on the same session replaces the listening stream; the server must end the old one (#16)
            String sessionId = initializeSession();
            SseClient replaced = new SseClient(listeningStreamRequest(sessionId, null));
            clients.add(replaced);
            replaced.awaitLiveStream();
            SseClient successor = new SseClient(listeningStreamRequest(sessionId, streamEventId()));
            clients.add(successor);
            successor.awaitLiveStream();
            replaced.awaitResponseEnd();

            for (SseClient client : clients) {
                client.awaitLiveStream();
            }
            assertThat(connectionCount()).isGreaterThanOrEqualTo(baseline + clients.size());
        } finally {
            // Clients go away without the server noticing, like a killed process or a dropped proxy connection
            for (SseClient client : clients) {
                client.close();
            }
        }

        // Keep-alive writes to every stream each second, and a failed write releases the connection
        assertThat(awaitConnectionCount(baseline, Duration.ofSeconds(15)))
                .as("Tomcat connections left open after all SSE clients were aborted")
                .isLessThanOrEqualTo(baseline);
    }

    private long awaitConnectionCount(long expected, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        long count = connectionCount();
        while (count > expected && System.nanoTime() < deadline) {
            Thread.sleep(200);
            count = connectionCount();
        }
        return count;
    }

    private long connectionCount() {
        TomcatWebServer webServer = (TomcatWebServer) context.getWebServer();
        return ((AbstractProtocol<?>) webServer.getTomcat().getConnector().getProtocolHandler()).getConnectionCount();
    }

    private String initializeSession() throws IOException {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":"
                + "\"2025-06-18\",\"capabilities\":{},\"clientInfo\":{\"name\":\"leak-test\",\"version\":\"1\"}}}";
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        try (Socket socket = new Socket("localhost", port)) {
            socket.setSoTimeout(10_000);
            socket.getOutputStream().write(("POST /mcp HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n"
                    + "Content-Type: application/json\r\nAccept: application/json, text/event-stream\r\n"
                    + "Content-Length: " + bytes.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().write(bytes);
            String response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            Matcher matcher = SESSION_ID.matcher(response);
            assertThat(matcher.find()).as("session id in initialize response").isTrue();
            return matcher.group(1);
        }
    }

    private static String listeningStreamRequest(String sessionId, String lastEventId) {
        return "GET /mcp HTTP/1.1\r\nHost: localhost\r\nAccept: text/event-stream\r\nMcp-Session-Id: " + sessionId
                + "\r\n" + (lastEventId != null ? "Last-Event-ID: " + lastEventId + "\r\n" : "") + "\r\n";
    }

    /** An event id of the form the server uses on listening streams. */
    private static String streamEventId() {
        return UUID.randomUUID() + "_" + UUID.randomUUID();
    }

    /** A raw HTTP/1.1 client, so that the test controls exactly when and how the connection is closed. */
    private final class SseClient implements AutoCloseable {

        private final Socket socket;
        private final InputStream in;
        private final String requestLine;
        private boolean live;

        SseClient(String request) throws IOException {
            requestLine = request.lines().findFirst().orElseThrow();
            socket = new Socket("localhost", port);
            socket.setSoTimeout(5_000);
            in = new BufferedInputStream(socket.getInputStream());
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
        }

        /**
         * Waits for an SSE response and a keep-alive ping on it: the stream is open and written to. A listening
         * stream sends its headers with its first write, so without keep-alive this already fails.
         */
        void awaitLiveStream() throws IOException {
            if (live) {
                return;
            }
            try {
                String headers = readUntil("\r\n\r\n").toLowerCase(Locale.ROOT);
                assertThat(headers).as(requestLine)
                        .startsWith("http/1.1 200").contains("content-type: text/event-stream");
                readUntil("\"ping\"");
            } catch (SocketTimeoutException e) {
                throw new AssertionError("No keep-alive ping within 5s on " + requestLine
                        + ": a stream that is never written to leaks its connection when the client goes away", e);
            }
            live = true;
        }

        /** Waits until the server has ended the response (chunked terminator or closed connection). */
        void awaitResponseEnd() throws IOException {
            readUntil("\r\n0\r\n\r\n");
        }

        private String readUntil(String marker) throws IOException {
            ByteArrayOutputStream read = new ByteArrayOutputStream();
            while (!read.toString(StandardCharsets.UTF_8).endsWith(marker)) {
                int b = in.read();
                if (b < 0) {
                    if (marker.startsWith("\r\n0")) {
                        return read.toString(StandardCharsets.UTF_8);
                    }
                    throw new IOException("Connection closed before " + marker + ": " + read);
                }
                read.write(b);
            }
            return read.toString(StandardCharsets.UTF_8);
        }

        /** Closes with FIN, as a killed process or nginx does, by draining unread data first (else RST). */
        @Override
        public void close() throws IOException {
            try {
                while (in.available() > 0) {
                    in.skip(in.available());
                }
            } finally {
                socket.close();
            }
        }
    }
}
