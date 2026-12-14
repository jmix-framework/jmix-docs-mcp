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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Regression test for the CLOSE-WAIT leak of #12: SSE streams whose clients are gone must not keep their
 * connections open.
 * <p>
 * MCP transports open SSE streams with no async timeout, so the server notices a dead client only when it writes
 * to the stream. Without keep-alive nothing is written, and the connection stays open in CLOSE-WAIT forever.
 * Tomcat counts it until {@code maxConnections} is reached and new clients are refused. This test counts
 * Tomcat's connections directly, so it needs no OS tools such as {@code lsof} or {@code ss}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "rate-limit.ip.capacity=20",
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

        List<Socket> clients = new ArrayList<>();
        for (int i = 0; i < STREAMS_PER_KIND; i++) {
            // Legacy SSE stream
            clients.add(openStream("GET /sse HTTP/1.1\r\nHost: localhost\r\nAccept: text/event-stream\r\n\r\n"));

            // Streamable HTTP listening stream
            clients.add(openStream(listeningStreamRequest(initializeSession(), null)));

            // Streamable HTTP listening stream reconnected by a TypeScript client (#16)
            clients.add(openStream(listeningStreamRequest(initializeSession(),
                    UUID.randomUUID() + "_" + UUID.randomUUID())));
        }
        assertThat(connectionCount()).isGreaterThanOrEqualTo(baseline + clients.size());

        // Clients go away without the server noticing, like a killed process or a dropped proxy connection
        for (Socket client : clients) {
            client.close();
        }

        // Keep-alive writes to every stream each second; the second write after the peer is gone fails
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

    /**
     * Sends the request and waits for the response headers. A listening stream sends its headers with its first
     * write, the first keep-alive ping; without keep-alive they never come, and the stream is open after the wait.
     */
    private Socket openStream(String request) throws IOException {
        Socket socket = new Socket("localhost", port);
        socket.setSoTimeout(3_000);
        socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
        try {
            assertThat(readHeaders(socket.getInputStream())).startsWith("HTTP/1.1 200");
        } catch (SocketTimeoutException e) {
            // no write to the stream yet
        }
        return socket;
    }

    private static String readHeaders(InputStream in) throws IOException {
        ByteArrayOutputStream headers = new ByteArrayOutputStream();
        int matched = 0;
        byte[] end = {'\r', '\n', '\r', '\n'};
        while (matched < end.length) {
            int b = in.read();
            if (b < 0) {
                throw new IOException("Connection closed before the response headers ended: " + headers);
            }
            headers.write(b);
            matched = b == end[matched] ? matched + 1 : (b == '\r' ? 1 : 0);
        }
        return headers.toString(StandardCharsets.US_ASCII);
    }
}
