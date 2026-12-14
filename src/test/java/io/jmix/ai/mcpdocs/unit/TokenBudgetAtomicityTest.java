package io.jmix.ai.mcpdocs.unit;

import io.jmix.ai.mcpdocs.admission.RateLimitProperties;
import io.jmix.ai.mcpdocs.admission.TokenBudgets;
import io.jmix.ai.mcpdocs.admission.TokenQuota;
import io.jmix.ai.mcpdocs.admission.LimitRejection;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A query is charged against all three windows of a budget at once: concurrent queries can never overdraw it,
 * and a rejected query charges no window.
 */
class TokenBudgetAtomicityTest {

    // The day is the tight window: it refills about 0.006 tokens/s, so slow threads cannot change the outcome
    private final TokenBudgets service = new TokenBudgets(properties(1_000_000, 1_000_000, 500));

    @Test
    void concurrentQueriesCannotOverdrawTheBudget() throws Exception {
        assertThat(service.tryConsume("10.0.0.9", 490)).isEmpty();

        // 32 different clients, each with room of its own: the shared budget decides
        int threads = 32;
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger accepted = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<?>> calls = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                String client = "10.1.0." + i;
                calls.add(pool.submit(() -> {
                    start.await();
                    if (service.tryConsume(client, 10).isEmpty()) {
                        accepted.incrementAndGet();
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> call : calls) {
                call.get(10, TimeUnit.SECONDS); // a failed call fails the test
            }
        } finally {
            pool.shutdownNow();
        }

        // Room for exactly one more query of 10 tokens, charged once in every window
        assertThat(accepted).hasValue(1);
        TokenQuota quota = service.remainingShared();
        assertThat(quota.perDay()).isZero();
        // the wide windows were charged too (they refill fast, so only below capacity is stable)
        assertThat(quota.perMinute()).isLessThan(1_000_000);
        assertThat(quota.perHour()).isLessThan(1_000_000);
    }

    @Test
    void aRejectedQueryChargesNoWindow() {
        assertThat(service.tryConsume("10.0.0.1", 600)).isPresent();

        TokenQuota quota = service.remainingForClient("10.0.0.1");
        assertThat(quota.perMinute()).isEqualTo(1_000_000);
        assertThat(quota.perHour()).isEqualTo(1_000_000);
        assertThat(quota.perDay()).isEqualTo(500);
    }

    @Test
    void globalRejectionGivesTheClientItsTokensBack() {
        assertThat(service.tryConsume("10.0.0.8", 450)).isEmpty();

        Optional<LimitRejection> rejection = service.tryConsume("10.0.0.2", 100);

        assertThat(rejection).map(LimitRejection::perClient).contains(false);
        TokenQuota quota = service.remainingForClient("10.0.0.2");
        assertThat(quota.perMinute()).isEqualTo(1_000_000);
        assertThat(quota.perHour()).isEqualTo(1_000_000);
        assertThat(quota.perDay()).isEqualTo(500);
    }

    @Test
    void clientRejectionLeavesTheSharedBudgetAlone() {
        assertThat(service.tryConsume("10.0.0.3", 450)).isEmpty();

        Optional<LimitRejection> rejection = service.tryConsume("10.0.0.3", 100);

        assertThat(rejection).map(LimitRejection::perClient).contains(true);
        // only the first charge reached the shared budget
        assertThat(service.remainingShared().perDay()).isEqualTo(50);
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
