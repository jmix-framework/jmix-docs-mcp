package io.jmix.ai.mcpdocs.admission;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A client unseen for {@code rate-limit.cache.expire-duration} is forgotten and starts with full limits again, its
 * daily token budget included (see {@link RateLimitProperties.Cache}). This pins that documented trade-off.
 */
class ForgottenClientTest {

    @Test
    void anIdleClientGetsItsDailyBudgetBack() throws Exception {
        RateLimitProperties properties = new RateLimitProperties();
        properties.getCache().setExpireDuration(Duration.ofMillis(200));
        TokenBudgets budgets = new TokenBudgets(properties);

        assertThat(budgets.tryConsume("10.0.0.1", 20_000)).isEmpty();
        assertThat(budgets.remainingForClient("10.0.0.1").perDay()).isEqualTo(480_000);

        Thread.sleep(500);

        assertThat(budgets.remainingForClient("10.0.0.1").perDay()).isEqualTo(500_000);
    }
}
