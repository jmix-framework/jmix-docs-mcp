package io.jmix.ai.mcpdocs.unit;

import io.jmix.ai.mcpdocs.config.RateLimitProperties;
import io.jmix.ai.mcpdocs.service.TokenBudgetService;
import io.jmix.ai.mcpdocs.service.TwoLevelLimiter;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A query is charged against all three windows of a budget at once: concurrent queries can never overdraw it,
 * and a rejected query charges no window.
 */
class TokenBudgetAtomicityTest {

    // The day is the tight window: it refills about 0.006 tokens/s, so slow threads cannot change the outcome
    private final TokenBudgetService service = new TokenBudgetService(properties(1_000_000, 1_000_000, 500));

    @Test
    void concurrentQueriesCannotOverdrawTheBudget() throws Exception {
        assertThat(service.tryConsumeGlobal(490)).isTrue();

        int threads = 32;
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger accepted = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    start.await();
                    if (service.tryConsumeGlobal(10)) {
                        accepted.incrementAndGet();
                    }
                    return null;
                });
            }
            start.countDown();
        } finally {
            pool.shutdown();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }

        // Room for exactly one more query of 10 tokens, charged once in every window
        assertThat(accepted).hasValue(1);
        TokenBudgetService.TokenQuota quota = service.getGlobalRemainingTokens();
        assertThat(quota.perDay()).isZero();
        // the wide windows were charged too (they refill fast, so only below capacity is stable)
        assertThat(quota.perMinute()).isLessThan(1_000_000);
        assertThat(quota.perHour()).isLessThan(1_000_000);
    }

    @Test
    void aRejectedQueryChargesNoWindow() {
        assertThat(service.tryConsumeForIp("10.0.0.1", 600)).isFalse();

        TokenBudgetService.TokenQuota quota = service.getRemainingTokensForIp("10.0.0.1");
        assertThat(quota.perMinute()).isEqualTo(1_000_000);
        assertThat(quota.perHour()).isEqualTo(1_000_000);
        assertThat(quota.perDay()).isEqualTo(500);
    }

    @Test
    void globalRejectionGivesTheClientItsTokensBack() {
        assertThat(service.tryConsumeGlobal(450)).isTrue();

        Optional<TwoLevelLimiter.Rejection> rejection = service.tryConsume("10.0.0.2", 100);

        assertThat(rejection).map(TwoLevelLimiter.Rejection::scope).contains(TwoLevelLimiter.Scope.GLOBAL);
        TokenBudgetService.TokenQuota quota = service.getRemainingTokensForIp("10.0.0.2");
        assertThat(quota.perMinute()).isEqualTo(1_000_000);
        assertThat(quota.perHour()).isEqualTo(1_000_000);
        assertThat(quota.perDay()).isEqualTo(500);
    }

    @Test
    void clientRejectionLeavesTheSharedBudgetAlone() {
        assertThat(service.tryConsumeForIp("10.0.0.3", 450)).isTrue();

        Optional<TwoLevelLimiter.Rejection> rejection = service.tryConsume("10.0.0.3", 100);

        assertThat(rejection).map(TwoLevelLimiter.Rejection::scope).contains(TwoLevelLimiter.Scope.IP);
        assertThat(service.getGlobalRemainingTokens().perDay()).isEqualTo(500);
    }

    private static RateLimitProperties properties(int perMinute, int perHour, int perDay) {
        RateLimitProperties properties = new RateLimitProperties();
        properties.getTokens().getIp().setPerMinute(perMinute);
        properties.getTokens().getIp().setPerHour(perHour);
        properties.getTokens().getIp().setPerDay(perDay);
        properties.getTokens().getGlobal().setPerMinute(perMinute);
        properties.getTokens().getGlobal().setPerHour(perHour);
        properties.getTokens().getGlobal().setPerDay(perDay);
        return properties;
    }
}
