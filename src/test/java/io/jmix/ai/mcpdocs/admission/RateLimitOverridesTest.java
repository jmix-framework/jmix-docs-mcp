package io.jmix.ai.mcpdocs.admission;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/** Overriding one value of a limit keeps the defaults of the others. */
class RateLimitOverridesTest {

    @Configuration
    @EnableConfigurationProperties(RateLimitProperties.class)
    static class Limits {
    }

    private final ApplicationContextRunner limits = new ApplicationContextRunner().withUserConfiguration(Limits.class);

    @Test
    void anOverrideKeepsTheOtherDefaults() {
        limits.withPropertyValues("rate-limit.global.capacity=5").run(context -> {
            RateLimitProperties properties = context.getBean(RateLimitProperties.class);
            assertThat(properties.getGlobal().getCapacity()).isEqualTo(5);
            assertThat(properties.getGlobal().getRefillDuration()).hasMinutes(1);
            assertThat(properties.getIp().getCapacity()).isEqualTo(300);
        });
    }
}
