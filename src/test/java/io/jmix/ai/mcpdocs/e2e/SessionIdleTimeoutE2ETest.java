package io.jmix.ai.mcpdocs.e2e;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Abandoned Streamable HTTP sessions are evicted after the idle timeout instead of piling up
 * until the transport's session cap rejects new clients.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "rate-limit.ip.capacity=20",
        "spring.ai.mcp.server.streamable-http.keep-alive-interval=1s",
        "mcp.server.streamable-http.session-idle-timeout=2s"
})
class SessionIdleTimeoutE2ETest extends BaseE2ETest {

    @Test
    void idleSessionIsEvicted() throws Exception {
        String session = rawSession();
        String listTools = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}";
        assertThat(rawPost(session, listTools).statusCode()).isEqualTo(200);

        // The sweep runs every idle-timeout interval: after two of them the session is gone
        Thread.sleep(5_000);

        assertThat(rawPost(session, listTools).statusCode()).isEqualTo(404);
    }
}
