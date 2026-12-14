package io.jmix.ai.mcpdocs.e2e;

import io.jmix.ai.mcpdocs.admission.LimitRejection;
import io.jmix.ai.mcpdocs.admission.RequestLimits;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** Request limits on real HTTP calls; the test profile allows 3 requests per 5 seconds per client. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@ActiveProfiles("test")
class RateLimitE2ETest extends BaseE2ETest {

    @MockitoSpyBean
    private RequestLimits requestLimits;

    @Test
    void theFourthRequestOfAClientIsRefusedOnAnyConnection() {
        try (McpSyncClient client = streamableClient()) {
            for (int i = 0; i < 3; i++) {
                assertThat(search(client, "Query " + i).isError()).isFalse();
            }
        }
        try (McpSyncClient client = streamableClient()) {
            McpSchema.CallToolResult refused = search(client, "Query 4");

            assertThat(refused.isError()).isTrue();
            assertThat(text(refused)).matches("Rate limit exceeded \\(per-client limit\\)\\. Retry after [1-5]s");
        }
    }

    @Test
    void aGlobalRefusalSaysSo() {
        doReturn(Optional.of(new LimitRejection(false, Duration.ofSeconds(42)))).when(requestLimits).tryConsume(anyString());

        try (McpSyncClient client = streamableClient()) {
            assertThat(text(search(client, "Jmix"))).isEqualTo("Rate limit exceeded (global limit). Retry after 42s");
        }
    }

    @Test
    void theLimitRefillsAfterItsDuration() throws Exception {
        try (McpSyncClient client = streamableClient()) {
            for (int i = 0; i < 3; i++) {
                search(client, "Query " + i);
            }
            assertThat(search(client, "Refused").isError()).isTrue();

            Thread.sleep(6_000);

            assertThat(search(client, "After refill").isError()).isFalse();
        }
    }

    @Test
    void legacySseCallsAreChargedToTheClientIp() {
        try (McpSyncClient client = sseClient()) {
            search(client, "Jmix");
        }

        // the test clients connect from 127.0.0.1; a call handled off the request thread would be charged to "unknown"
        verify(requestLimits).tryConsume("127.0.0.1");
        verify(requestLimits, never()).tryConsume("unknown");
    }
}
