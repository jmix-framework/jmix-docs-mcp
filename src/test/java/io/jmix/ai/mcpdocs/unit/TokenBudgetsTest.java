package io.jmix.ai.mcpdocs.unit;

import io.jmix.ai.mcpdocs.admission.LimitRejection;
import io.jmix.ai.mcpdocs.util.OtherClients;
import io.jmix.ai.mcpdocs.search.JmixDocsTool;
import io.jmix.ai.mcpdocs.search.DocsBackendClient;
import io.jmix.ai.mcpdocs.admission.RequestLimits;
import io.jmix.ai.mcpdocs.admission.TokenBudgets;
import io.jmix.ai.mcpdocs.admission.TokenQuota;
import io.jmix.ai.mcpdocs.util.data.MockMcpResponseProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import io.modelcontextprotocol.spec.McpSchema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * Unit tests for TokenBudgets.
 * Tests token consumption logic without HTTP layer.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@ActiveProfiles("test")
class TokenBudgetsTest {

    @Autowired
    private TokenBudgets tokenBudgets;

    @Autowired
    private RequestLimits requestLimits;

    @Autowired
    private JmixDocsTool jmixDocsTool;

    @MockitoBean
    private DocsBackendClient searchService;

    @BeforeEach
    void setUp() {
        when(searchService.search(anyString(), any())).thenReturn(MockMcpResponseProvider.JMIX_DOCS_SEARCH_RESPONSE);
    }

    @Test
    void testInitialQuotaMatchesConfiguration() {
        TokenQuota quota = tokenBudgets.remainingShared();

        assertThat(quota.perMinute()).isEqualTo(500);
        assertThat(quota.perHour()).isEqualTo(5000);
        assertThat(quota.perDay()).isEqualTo(50000);
    }

    @Test
    void testConsumeTokensDecreasesQuota() {
        assertThat(tokenBudgets.tryConsume("10.0.0.50", 50)).isEmpty();

        TokenQuota quota = tokenBudgets.remainingShared();
        assertThat(quota.perMinute()).isEqualTo(450);
        assertThat(quota.perHour()).isEqualTo(4950);
        assertThat(quota.perDay()).isEqualTo(49950);
    }

    @Test
    void testConsumeMoreThanAvailableFails() {
        assertThat(tokenBudgets.tryConsume("10.0.0.51", 501)).isPresent();

        // Quota should remain unchanged
        TokenQuota quota = tokenBudgets.remainingShared();
        assertThat(quota.perMinute()).isEqualTo(500);
    }

    @Test
    void testPerIpQuotaIsIndependent() {
        tokenBudgets.tryConsume("192.168.1.1", 50);

        TokenQuota ip1 = tokenBudgets.remainingForClient("192.168.1.1");
        TokenQuota ip2 = tokenBudgets.remainingForClient("192.168.1.2");

        assertThat(ip1.perMinute()).isEqualTo(450);
        assertThat(ip2.perMinute()).isEqualTo(500);  // Untouched
    }

    @Test
    void testMultipleTimeWindowsEnforcedIndependently() {
        // Exhaust the shared per-minute window
        assertThat(tokenBudgets.tryConsume("10.0.0.52", 500)).isEmpty();

        // Another client is refused by the shared budget, although the hour and the day have room
        assertThat(tokenBudgets.tryConsume("10.0.0.53", 1)).map(LimitRejection::perClient).contains(false);

        TokenQuota quota = tokenBudgets.remainingShared();
        assertThat(quota.perMinute()).isZero();
        assertThat(quota.perHour()).isEqualTo(4500);
        assertThat(quota.perDay()).isEqualTo(49500);
    }

    @Test
    void testEmptyQueryConsumesZeroTokens() {
        TokenQuota beforeQuota = tokenBudgets.remainingShared();

        // Empty query estimates to 0 tokens (ceil(0/4) = 0)
        jmixDocsTool.search("", null, null, null);

        TokenQuota afterQuota = tokenBudgets.remainingShared();

        // Empty query should consume 0 tokens
        // Note: tryConsume(0) succeeds without consuming tokens
        assertThat(afterQuota.perMinute()).isEqualTo(beforeQuota.perMinute());
    }

    @Test
    void testSmallQueryConsumesMinimalTokens() {
        TokenQuota beforeQuota = tokenBudgets.remainingShared();

        // Small query (~1 token)
        jmixDocsTool.search("a", null, null, null);

        TokenQuota afterQuota = tokenBudgets.remainingShared();

        // Should consume minimal tokens (1 token)
        long consumed = beforeQuota.perMinute() - afterQuota.perMinute();
        assertThat(consumed).isBetween(0L, 2L);
    }

    @Test
    void testDirectToolCallWithExcessiveLengthReturnsError() {
        String longQuery = "a".repeat(2001);

        McpSchema.CallToolResult result = jmixDocsTool.search(longQuery, null, null, null);

        assertThat(result.isError()).isTrue();
        McpSchema.TextContent textContent = (McpSchema.TextContent) result.content().get(0);
        assertThat(textContent.text()).contains("Validation error")
                .contains("exceeds maximum length of 2000 characters");
    }

    @Test
    void testRateLimitRejectionSaysWhichLimitAndWhenToRetry() {
        // the test profile allows 3 requests per 5 seconds per client
        for (int i = 0; i < 3; i++) {
            assertThat(requestLimits.tryConsume("unknown")).isEmpty();
        }

        McpSchema.CallToolResult result = jmixDocsTool.search("test", null, null, null);

        assertThat(result.isError()).isTrue();
        McpSchema.TextContent textContent = (McpSchema.TextContent) result.content().get(0);
        assertThat(textContent.text()).matches("Rate limit exceeded \\(per-client limit\\)\\. Retry after [1-5]s");
    }

    @Test
    void testDirectToolCallWhenGlobalBudgetExhausted() {
        OtherClients.spendSharedTokens(tokenBudgets, 500);

        McpSchema.CallToolResult result = jmixDocsTool.search("test", null, null, null);

        assertThat(result.isError()).isTrue();
        McpSchema.TextContent textContent = (McpSchema.TextContent) result.content().get(0);
        assertThat(textContent.text()).startsWith("Global token budget exceeded. Remaining: ");
    }

    @Test
    void testDirectToolCallWhenIpBudgetExhausted() {
        // Exhaust IP budget for "unknown" (default IP in non-HTTP context)
        tokenBudgets.tryConsume("unknown", 500);

        McpSchema.CallToolResult result = jmixDocsTool.search("test", null, null, null);

        assertThat(result.isError()).isTrue();
        McpSchema.TextContent textContent = (McpSchema.TextContent) result.content().get(0);
        assertThat(textContent.text()).startsWith("Token budget exceeded for IP unknown. Remaining: ");
    }

    @Test
    void testGlobalLimitBlocksEvenWhenIpHasCapacity() {
        OtherClients.spendSharedTokens(tokenBudgets, 500);

        TokenQuota ipQuota = tokenBudgets.remainingForClient("192.168.1.1");
        assertThat(ipQuota.perMinute()).isEqualTo(500);

        McpSchema.CallToolResult result = jmixDocsTool.search("test", null, null, null);

        assertThat(result.isError()).isTrue();
        McpSchema.TextContent textContent = (McpSchema.TextContent) result.content().get(0);
        assertThat(textContent.text()).startsWith("Global token budget exceeded. Remaining: ");
    }

    @Test
    void testExactCharacterLimitBoundaryIsAccepted() {
        // Exactly the 2000-character limit; its 500 estimated tokens fit the input limit and the budgets (500)
        McpSchema.CallToolResult result = jmixDocsTool.search("a".repeat(2000), null, null, null);

        assertThat(result.isError()).as("%s", result.content()).isFalse();
    }

    @Test
    void testTokenQuotaToStringFormat() {
        TokenQuota quota = tokenBudgets.remainingShared();
        String str = quota.toString();

        assertThat(str).contains("500/min");
        assertThat(str).contains("5000/hour");
        assertThat(str).contains("50000/day");
    }

    @Test
    void testLargeTokenConsumptionDecreasesAllWindows() {
        OtherClients.spendSharedTokens(tokenBudgets, 200);

        TokenQuota quota = tokenBudgets.remainingShared();
        assertThat(quota.perMinute()).isEqualTo(300);
        assertThat(quota.perHour()).isEqualTo(4800);
        assertThat(quota.perDay()).isEqualTo(49800);
    }

    @Test
    void testConsumingExactlyRemainingAmount() {
        OtherClients.spendSharedTokens(tokenBudgets, 500);

        TokenQuota quota = tokenBudgets.remainingShared();
        assertThat(quota.perMinute()).isZero();
    }

    @Test
    void testMultipleIpBucketsAreCachedIndependently() {
        tokenBudgets.tryConsume("192.168.1.1", 10);
        tokenBudgets.tryConsume("192.168.1.2", 20);
        tokenBudgets.tryConsume("192.168.1.3", 30);

        assertThat(tokenBudgets.remainingForClient("192.168.1.1").perMinute()).isEqualTo(490);
        assertThat(tokenBudgets.remainingForClient("192.168.1.2").perMinute()).isEqualTo(480);
        assertThat(tokenBudgets.remainingForClient("192.168.1.3").perMinute()).isEqualTo(470);
    }
}
