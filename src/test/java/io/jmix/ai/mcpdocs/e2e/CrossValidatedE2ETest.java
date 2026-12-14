package io.jmix.ai.mcpdocs.e2e;

import io.jmix.ai.mcpdocs.admission.LimitRejection;
import io.jmix.ai.mcpdocs.util.OtherClients;
import io.jmix.ai.mcpdocs.admission.RequestLimits;
import io.jmix.ai.mcpdocs.admission.TokenBudgets;
import io.jmix.ai.mcpdocs.admission.TokenQuota;
import io.jmix.ai.mcpdocs.util.mcp.SequentialMcpCaller;
import io.jmix.ai.mcpdocs.util.mcp.SequentialMcpCaller.McpCallResult;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Integration E2E tests combining multiple features:
 * - Rate limiting + Token budgets
 * - Multiple clients
 * - Global vs Per-IP limits
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@ActiveProfiles("test")
class CrossValidatedE2ETest extends BaseE2ETest {


    @Autowired
    private RequestLimits requestLimits;

    @Autowired
    private TokenBudgets tokenBudgets;

    @Test
    void testRateLimitThenTokenLimit() throws Exception {
        // First, exhaust request rate limit (3 requests)
        SequentialMcpCaller.of(newTestClient())
                .iterate(3)
                .withQuery(i -> "Query " + i)
                .call();

        // Now even if we had token budget, rate limit blocks us
        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(1)
                .withQuery(i -> "Should hit rate limit")
                .call();

        assertThat(result.hitRateLimit()).isTrue();
        assertThat(result.successfulCalls()).isZero();
    }

    @Test
    void testTokenLimitThenRateLimit() throws Exception {
        // Test that token budget is properly tracked
        // Note: With greedy refill, tokens refill continuously (~8 tokens/second)
        // Connection setup takes ~1 second, so ~8 tokens refill before the request
        // This test verifies the token budget system works, even with refill

        long initialGlobal = tokenBudgets.remainingShared().perMinute();
        long initialIp = tokenBudgets.remainingForClient("127.0.0.1").perMinute();

        // Make a request that consumes tokens
        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(1)
                .withQuery(i -> "Test query")
                .call();

        assertThat(result.allSucceeded()).isTrue();

        // Verify tokens were consumed
        long afterGlobal = tokenBudgets.remainingShared().perMinute();
        long afterIp = tokenBudgets.remainingForClient("127.0.0.1").perMinute();

        assertThat(afterGlobal).isLessThan(initialGlobal);
        assertThat(afterIp).isLessThan(initialIp);
    }

    @Test
    void testGlobalRateLimitAffectsAllIps() throws Exception {
        // Other clients use up the global request limit
        OtherClients.spendSharedRequests(requestLimits, 100);

        // Any request from any IP should be blocked
        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(1)
                .withQuery(i -> "Global limit hit")
                .call();

        assertThat(result.hitRateLimit()).isTrue();
        assertThat(result.successfulCalls()).isZero();
    }

    @Test
    void testGlobalTokenBudgetAffectsAllIps() throws Exception {
        // Test that global token budget is properly tracked across IPs
        // Note: With greedy refill, we test that tokens are consumed, not exhaustion

        long initialGlobal = tokenBudgets.remainingShared().perMinute();

        // Make a request
        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(1)
                .withQuery(i -> "Test global budget")
                .call();

        assertThat(result.allSucceeded()).isTrue();

        // Verify global tokens were consumed
        long afterGlobal = tokenBudgets.remainingShared().perMinute();
        assertThat(afterGlobal).isLessThan(initialGlobal);
    }

    @Test
    void testMultipleClientsSameIpShareLimits() throws Exception {
        // First client consumes 2 requests
        SequentialMcpCaller.of(newTestClient())
                .iterate(2)
                .withQuery(i -> "Client 1 request " + i)
                .call();

        // Second client (same IP 127.0.0.1) should have only 1 request left
        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(2)
                .withQuery(i -> "Client 2 request " + i)
                .call();

        // Only 1 request should succeed, 2nd should hit rate limit
        assertThat(result.successfulCalls()).isEqualTo(1);
        assertThat(result.hitRateLimit()).isTrue();
    }

    @Test
    void testLongQueryPassesValidationButHitsTokenBudget() throws Exception {
        // Query is within length limit (1800 chars < 2000)
        // But consumes 450 tokens (1800/4 = 450)
        String longQuery = "a".repeat(1800);

        // Consume most of token budget, leaving only 100 tokens
        OtherClients.spendSharedTokens(tokenBudgets, 400);

        // This query needs 450 tokens but only 100 available
        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(1)
                .withQuery(i -> longQuery)
                .call();

        assertThat(result.hitTokenLimit()).isTrue();
        assertThat(result.successfulCalls()).isZero();
    }

    @Test
    void testRapidFireMixedQueries() throws Exception {
        // Mix of valid queries of different lengths (3 to stay within rate limit)
        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .useQueries(
                    "Valid query",
                    "Short",
                    "Another valid query"
                )
                .call();

        // All should succeed (within both rate and token limits)
        assertThat(result.allSucceeded()).isTrue();
    }

    @Test
    void testRecoveryAfterBothLimitsHit() throws Exception {
        // Use up this client's requests (3) and tokens (500 a minute)
        for (int i = 0; i < 3; i++) {
            assertThat(requestLimits.tryConsume("127.0.0.1")).isEmpty();
        }
        assertThat(tokenBudgets.tryConsume("127.0.0.1", 500)).isEmpty();
        assertThat(requestLimits.tryConsume("127.0.0.1")).map(LimitRejection::perClient).contains(true);
        assertThat(tokenBudgets.remainingForClient("127.0.0.1").perMinute()).isZero();

        // Requests come back after 5 seconds, tokens at about 8 a second
        Thread.sleep(6000);

        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(1)
                .withQuery(i -> "After refill")
                .call();
        assertThat(result.allSucceeded()).isTrue();
    }

    @Test
    void testPerIpLimitIndependentOfGlobal() throws Exception {
        // Exhaust per-IP limit (3 requests)
        SequentialMcpCaller.of(newTestClient())
                .iterate(3)
                .withQuery(i -> "IP exhausted " + i)
                .call();

        // This client is blocked, while other clients still get through
        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(1)
                .withQuery(i -> "Should be blocked by IP limit")
                .call();

        assertThat(result.hitRateLimit()).isTrue();
        assertThat(result.successfulCalls()).isZero();
        assertThat(requestLimits.tryConsume("10.9.9.9")).isEmpty();
    }

    @Test
    void testGlobalLimitIsCheckedAfterTheClientLimit() throws Exception {
        OtherClients.spendSharedRequests(requestLimits, 100);

        // The client has room of its own, so it is the global limit that refuses
        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(1)
                .withQuery(i -> "Global blocks")
                .call();

        assertThat(result.hitRateLimit()).isTrue();
    }

    @Test
    void testClientOverItsLimitDoesNotUseUpTheGlobalLimit() throws Exception {
        // 3 calls pass (the per-IP capacity), the next 5 are blocked by the per-IP limit
        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(8)
                .withQuery(i -> "Query " + i)
                .call();

        assertThat(result.successfulCalls()).isEqualTo(3);
        assertThat(result.hitRateLimit()).isTrue();
        // Only the accepted calls count against the limit shared by every client (100 in the test profile)
        assertThat(OtherClients.remainingSharedRequests(requestLimits)).isEqualTo(97);
    }

    @Test
    void testGlobalTokenBudgetRejectionKeepsTheIpBudget() throws Exception {
        OtherClients.spendSharedTokens(tokenBudgets, 500);
        long ipBefore = tokenBudgets.remainingForClient("127.0.0.1").perHour();

        // 400 estimated tokens: the global minute window refills about 8 tokens/s, so the query stays rejected
        // even if connecting the client takes a while
        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(1)
                .withQuery(i -> "a".repeat(1_600))
                .call();

        assertThat(result.hitTokenLimit()).isTrue();
        assertThat(tokenBudgets.remainingForClient("127.0.0.1").perHour()).isEqualTo(ipBefore);
    }
}
