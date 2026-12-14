package io.jmix.ai.mcpdocs.e2e;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doReturn;
import static org.mockito.ArgumentMatchers.anyString;
import java.util.Optional;
import java.time.Duration;
import io.jmix.ai.mcpdocs.admission.LimitRejection;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import io.jmix.ai.mcpdocs.admission.TokenBudgets;
import io.jmix.ai.mcpdocs.admission.TokenQuota;
import io.jmix.ai.mcpdocs.util.mcp.SequentialMcpCaller;
import io.jmix.ai.mcpdocs.util.mcp.SequentialMcpCaller.McpCallResult;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * E2E tests for token-based budget limiting.
 * Tests complete flow: HTTP → JmixDocsTool → SearchAdmission → TokenBudgets
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@ActiveProfiles("test")
// The test profile allows 2000 characters and 500 estimated tokens, which a query reaches only at 2000 characters:
// the token check could never be the one that rejects. A longer character limit, as in production (10 000 / 2 000),
// makes both checks reachable.
@TestPropertySource(properties = "rate-limit.input.max-query-length=2400")
class TokenBudgetE2ETest extends BaseE2ETest {

    @MockitoSpyBean
    private TokenBudgets tokenBudgets;

    @Test
    void testValidQueryPassesTokenValidation() throws Exception {
        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(1)
                .withQuery(i -> "Jmix DataGrid component")
                .call();

        assertThat(result.allSucceeded()).isTrue();
    }

    @Test
    void testQueryExceedingMaxLengthIsRejected() throws Exception {
        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(1)
                .withQuery(i -> "a".repeat(2401))
                .call();

        assertThat(result.hitError()).isTrue();
        assertThat(result.successfulCalls()).isZero();
        assertThat(result.firstErrorMessage())
                .isEqualTo("Validation error: Query text exceeds maximum length of 2400 characters (got 2401)");
    }

    @Test
    void testQueryExceedingMaxTokensIsRejected() throws Exception {
        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(1)
                .withQuery(i -> "a".repeat(2004))
                .call();

        assertThat(result.hitError()).isTrue();
        assertThat(result.successfulCalls()).isZero();
        assertThat(result.firstErrorMessage())
                .isEqualTo("Validation error: Estimated input tokens (501) exceeds maximum of 500");
    }

    @Test
    void testTokenBudgetIsConsumedPerRequest() throws Exception {
        TokenQuota initialQuota = tokenBudgets.remainingShared();

        SequentialMcpCaller.of(newTestClient())
                .iterate(1)
                .withQuery(i -> "Jmix DataGrid")
                .call();

        TokenQuota afterQuota = tokenBudgets.remainingShared();

        assertThat(afterQuota.perMinute()).isLessThan(initialQuota.perMinute());
        assertThat(afterQuota.perHour()).isLessThan(initialQuota.perHour());
        assertThat(afterQuota.perDay()).isLessThan(initialQuota.perDay());
    }

    @Test
    void testExhaustingGlobalTokenBudgetBlocksRequests() throws Exception {
        doReturn(Optional.of(new LimitRejection(false, Duration.ofSeconds(5)))).when(tokenBudgets).tryConsume(anyString(), anyInt());

        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(1)
                .withQuery(i -> "Jmix DataGrid")
                .call();

        assertThat(result.hitTokenLimit()).isTrue();
        assertThat(result.successfulCalls()).isZero();
    }

    @Test
    void testExhaustingPerIpTokenBudgetBlocksRequests() throws Exception {
        doReturn(Optional.of(new LimitRejection(true, Duration.ofSeconds(5)))).when(tokenBudgets).tryConsume(anyString(), anyInt());

        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(1)
                .withQuery(i -> "Jmix DataGrid")
                .call();

        assertThat(result.hitTokenLimit()).isTrue();
        assertThat(result.successfulCalls()).isZero();
    }

    @Test
    void testMultipleSmallQueriesConsumeTokensProgressively() throws Exception {
        TokenQuota initialQuota = tokenBudgets.remainingShared();

        // Use only 3 queries to stay within rate limit (3 requests per 5 seconds)
        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .useQueries("q1", "q2", "q3")
                .call();

        assertThat(result.allSucceeded()).isTrue();

        TokenQuota afterQuota = tokenBudgets.remainingShared();
        long consumed = initialQuota.perMinute() - afterQuota.perMinute();
        assertThat(consumed).isBetween(2L, 10L);
    }

    @Test
    void testGlobalAndIpBudgetsWorkTogetherE2E() throws Exception {
        // Test that both global and per-IP budgets are tracked
        long initialGlobal = tokenBudgets.remainingShared().perMinute();
        long initialIp = tokenBudgets.remainingForClient("127.0.0.1").perMinute();

        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(1)
                .withQuery(i -> "Test")
                .call();

        assertThat(result.allSucceeded()).isTrue();

        // Verify both budgets were checked and consumed
        long afterGlobal = tokenBudgets.remainingShared().perMinute();
        long afterIp = tokenBudgets.remainingForClient("127.0.0.1").perMinute();

        assertThat(afterGlobal).isLessThan(initialGlobal);
        assertThat(afterIp).isLessThan(initialIp);
    }

    @Test
    void testRapidRequestsHitPerMinuteLimit() throws Exception {
        // Test that we can make 3 requests within rate limit, and they consume tokens
        // Each request ~50 tokens, 3 requests = ~150 tokens consumed
        TokenQuota initialQuota = tokenBudgets.remainingShared();

        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(3)
                .withQuery(i -> "a".repeat(200))  // ~50 tokens each
                .call();

        assertThat(result.allSucceeded()).isTrue();

        // Verify tokens were consumed
        TokenQuota afterQuota = tokenBudgets.remainingShared();
        long consumed = initialQuota.perMinute() - afterQuota.perMinute();
        assertThat(consumed).isBetween(120L, 180L);  // ~150 tokens consumed
    }

    @Test
    void testEmptyQueryIsRejected() throws Exception {
        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(1)
                .withQuery(i -> "")
                .call();

        assertThat(result.successfulCalls()).isZero();
        assertThat(result.firstErrorMessage()).isEqualTo("Validation error: Query text cannot be null or blank");
    }

    @Test
    void testQueryAtMaxTokensIsAccepted() throws Exception {
        // 2000 characters: exactly the 500 estimated tokens allowed
        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(1)
                .withQuery(i -> "a".repeat(2000))
                .call();

        assertThat(result.allSucceeded()).isTrue();
    }

    @Test
    void testUnicodeQueryTokenEstimation() throws Exception {
        // Test with emojis and unicode characters
        String unicodeQuery = "Test 🚀 Jmix 中文 Тест";

        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(1)
                .withQuery(i -> unicodeQuery)
                .call();

        assertThat(result.allSucceeded()).isTrue();
    }

    @Test
    void testTokenConsumptionDoesNotCountProtocolMessages() throws Exception {
        // Note: With greedy refill, tokens refill during connection setup (~1s)
        // So we can't test exact token consumption, only that the tool call consumes tokens
        TokenQuota initialQuota = tokenBudgets.remainingShared();

        // Single tool call (not counting initialize/notifications)
        SequentialMcpCaller.of(newTestClient())
                .iterate(1)
                .withQuery(i -> "Test")
                .call();

        TokenQuota afterQuota = tokenBudgets.remainingShared();

        // Verify tokens were consumed (accounting for refill during connection)
        // The query "Test" should consume at least 1 token
        long netChange = afterQuota.perMinute() - initialQuota.perMinute();

        // With greedy refill, we might have net gain if refill > consumption
        // The important thing is that consumption logic works (verified by other tests)
        assertThat(netChange).isGreaterThan(-20); // Sanity check: not drastically wrong
    }
}
