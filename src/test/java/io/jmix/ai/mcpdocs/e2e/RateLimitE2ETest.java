package io.jmix.ai.mcpdocs.e2e;

import io.jmix.ai.mcpdocs.util.mcp.McpSseTestClient;
import io.jmix.ai.mcpdocs.util.mcp.McpResponse;
import io.jmix.ai.mcpdocs.admission.LimitRejection;
import io.jmix.ai.mcpdocs.util.OtherClients;
import io.jmix.ai.mcpdocs.admission.RequestLimits;
import io.jmix.ai.mcpdocs.util.mcp.SequentialMcpCaller;
import io.jmix.ai.mcpdocs.util.mcp.SequentialMcpCaller.McpCallResult;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * E2E tests for request-based rate limiting.
 * Tests request rate limiting (SearchAdmission, RequestLimits) with real HTTP requests.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@ActiveProfiles("test")
class RateLimitE2ETest extends BaseE2ETest {

    @Autowired
    private RequestLimits requestLimits;

    @Test
    void testRequestsWithinLimitAreAccepted() throws Exception {
        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(3)
                .withQuery(i -> "Query " + i)
                .call();

        assertThat(result.successfulCalls()).isEqualTo(3);
        assertThat(result.allSucceeded()).isTrue();
    }

    @Test
    void testExceedingPerIpLimitIsRejected() throws Exception {
        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(5)
                .withQuery(i -> "Query " + i)
                .call();

        assertThat(result.successfulCalls()).isEqualTo(3);
        assertThat(result.hitRateLimit()).isTrue();
        assertThat(result.firstFailureIndex()).isEqualTo(3);
    }

    @Test
    void testGlobalRateLimitIsEnforced() throws Exception {
        // Other clients use up the global limit (100 requests per minute in the test profile)
        OtherClients.spendSharedRequests(requestLimits, 100);

        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(1)
                .withQuery(i -> "Should hit global limit")
                .call();

        assertThat(result.hitRateLimit()).isTrue();
        assertThat(result.successfulCalls()).isZero();
    }

    @Test
    void testEachRequestUsesOneRequestToken() throws Exception {
        assertThat(SequentialMcpCaller.of(newTestClient()).iterate(1).withQuery(i -> "Test").call().allSucceeded())
                .isTrue();

        // 3 requests per client: after one, exactly two more pass
        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(3)
                .withQuery(i -> "Test " + i)
                .call();

        assertThat(result.successfulCalls()).isEqualTo(2);
        assertThat(result.hitRateLimit()).isTrue();
    }

    @Test
    void testRateLimitResetAfterTimeout() throws Exception {
        // Exhaust limit
        SequentialMcpCaller.of(newTestClient())
                .iterate(3)
                .withQuery(i -> "Initial " + i)
                .call();

        // The client's limit is used up
        assertThat(requestLimits.tryConsume("127.0.0.1")).map(LimitRejection::perClient).contains(true);

        // Wait for refill (5 seconds from test profile)
        Thread.sleep(6000);

        // Should be able to make requests again
        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(1)
                .withQuery(i -> "After refill")
                .call();

        assertThat(result.allSucceeded())
                .isTrue();
    }

    @Test
    void testRateLimitWithLargePayload() throws Exception {
        // Large payload still counts as single request (but stays within token budget)
        // Query size: 300 chars = ~75 tokens, within per-IP limit of 100 tokens/min
        String largeQuery = "x".repeat(300);

        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(1)
                .withQuery(i -> largeQuery + " " + i)
                .call();

        assertThat(result.allSucceeded()).isTrue();
    }

    @Test
    void testRateLimitPersistsAcrossConnections() throws Exception {
        // First connection exhausts limit
        SequentialMcpCaller.of(newTestClient())
                .iterate(3)
                .withQuery(i -> "First connection " + i)
                .call();

        // Second connection (same IP) should still be blocked
        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(1)
                .withQuery(i -> "Second connection")
                .call();

        assertThat(result.hitRateLimit()).isTrue();
        assertThat(result.successfulCalls()).isZero();
    }

    @Test
    void legacySseCallsAreChargedToTheClientIp() throws Exception {
        // The test clients connect from 127.0.0.1: use up its requests
        for (int i = 0; i < 3; i++) {
            assertThat(requestLimits.tryConsume("127.0.0.1")).isEmpty();
        }

        try (McpSseTestClient client = newSseTestClient()) {
            client.connect();
            McpResponse.ToolCallResponse response = client.callTool("search-jmix-docs", Map.of("queryText", "Jmix"));

            assertThat(response.hasToolError()).as("refused: %s", response.getTextContent()).isTrue();
            assertThat(response.getTextContent()).startsWith("Rate limit exceeded (per-client limit)");
        }
    }
}
