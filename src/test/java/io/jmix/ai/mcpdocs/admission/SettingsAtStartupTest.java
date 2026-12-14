package io.jmix.ai.mcpdocs.admission;

import io.jmix.ai.mcpdocs.search.DocsBackendConfig;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/** Settings that would break the limits or the backend calls stop the startup and name the setting. */
class SettingsAtStartupTest {

    @Configuration
    @EnableConfigurationProperties(RateLimitProperties.class)
    static class Limits {
    }

    private final ApplicationContextRunner limits = new ApplicationContextRunner().withUserConfiguration(Limits.class);

    private final ApplicationContextRunner backend = new ApplicationContextRunner()
            .withUserConfiguration(DocsBackendConfig.class)
            .withBean(ObservationRegistry.class, ObservationRegistry::create);

    @Test
    void aZeroLimitStopsTheStartup() {
        limits.withPropertyValues("rate-limit.ip.capacity=0").run(context ->
                assertThat(context).hasFailed().getFailure().rootCause()
                        .hasMessage("rate-limit.ip.capacity must be positive, but was 0"));
        limits.withPropertyValues("rate-limit.tokens.global.per-day=-1").run(context ->
                assertThat(context).hasFailed().getFailure().rootCause()
                        .hasMessage("rate-limit.tokens.global.per-day must be positive, but was -1"));
        limits.withPropertyValues("rate-limit.cache.expire-duration=0s").run(context ->
                assertThat(context).hasFailed().getFailure().rootCause()
                        .hasMessage("rate-limit.cache.expire-duration must be at least 1ms, but was PT0S"));
    }

    @Test
    void anOverrideKeepsTheOtherDefaults() {
        limits.withPropertyValues("rate-limit.global.capacity=5").run(context -> {
            RateLimitProperties properties = context.getBean(RateLimitProperties.class);
            assertThat(properties.getGlobal().getCapacity()).isEqualTo(5);
            assertThat(properties.getGlobal().getRefillDuration()).hasMinutes(1);
            assertThat(properties.getIp().getCapacity()).isEqualTo(300);
        });
    }

    @Test
    void theBackendNeedsAUrlAndRealTimeouts() {
        backend.run(context -> assertThat(context).hasFailed().getFailure().rootCause()
                .hasMessage("jmix.ai.backend.url must be set"));
        backend.withPropertyValues("jmix.ai.backend.url=http://backend", "jmix.ai.backend.read-timeout=0s")
                .run(context -> assertThat(context).hasFailed().getFailure().rootCause()
                        .hasMessage("jmix.ai.backend.read-timeout must be at least 1ms, but was PT0S"));
        backend.withPropertyValues("jmix.ai.backend.url=http://backend")
                .run(context -> assertThat(context).hasNotFailed());
    }
}
