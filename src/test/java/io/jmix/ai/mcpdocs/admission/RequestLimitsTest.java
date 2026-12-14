package io.jmix.ai.mcpdocs.admission;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class RequestLimitsTest {

    @Test
    void aClientRefusedByTheGlobalLimitKeepsItsOwnRequest() throws Exception {
        RateLimitProperties properties = new RateLimitProperties();
        // one request an hour per client; the global limit has room for one and refills fast
        properties.getIp().setCapacity(1);
        properties.getIp().setRefillTokens(1);
        properties.getIp().setRefillDuration(Duration.ofHours(1));
        properties.getGlobal().setCapacity(1);
        properties.getGlobal().setRefillTokens(1);
        properties.getGlobal().setRefillDuration(Duration.ofMillis(200));
        RequestLimits limits = new RequestLimits(properties);

        assertThat(limits.tryConsume("10.0.0.1")).isEmpty();
        assertThat(limits.tryConsume("10.0.0.2")).map(LimitRejection::perClient).contains(false);

        Thread.sleep(500);

        // had the refused request been charged, the client's hourly request would be gone
        assertThat(limits.tryConsume("10.0.0.2")).isEmpty();
    }

    @Test
    void aClientOverItsLimitIsRefusedByItsOwnLimit() {
        RateLimitProperties properties = new RateLimitProperties();
        properties.getIp().setCapacity(2);
        properties.getIp().setRefillTokens(2);
        RequestLimits limits = new RequestLimits(properties);

        assertThat(limits.tryConsume("10.0.0.3")).isEmpty();
        assertThat(limits.tryConsume("10.0.0.3")).isEmpty();
        assertThat(limits.tryConsume("10.0.0.3")).hasValueSatisfying(rejection -> {
            assertThat(rejection.perClient()).isTrue();
            assertThat(rejection.retryAfter()).isPositive().isLessThanOrEqualTo(Duration.ofHours(1));
        });
    }
}
