package io.jmix.ai.mcpdocs;

import io.jmix.ai.mcpdocs.admission.RateLimitProperties;
import io.jmix.ai.mcpdocs.transport.SseCompatProperties;
import io.jmix.ai.mcpdocs.watchdog.WatchdogProperties;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** The defaults are the ones README, "Operations > Settings" documents. */
class DocumentedDefaultsTest {

    @Test
    void defaultsAreTheDocumentedOnes() {
        // README, "Operations > Settings" lists these; tests override every rate limit, so only this test reads them
        RateLimitProperties limits = new RateLimitProperties();
        assertThat(limits.getIp().getCapacity()).isEqualTo(300);
        assertThat(limits.getIp().getRefillDuration()).isEqualTo(Duration.ofHours(1));
        assertThat(limits.getGlobal().getCapacity()).isEqualTo(800);
        assertThat(limits.getGlobal().getRefillDuration()).isEqualTo(Duration.ofMinutes(1));
        assertThat(limits.getTokens().getIp().getPerMinute()).isEqualTo(20_000);
        assertThat(limits.getTokens().getIp().getPerHour()).isEqualTo(100_000);
        assertThat(limits.getTokens().getIp().getPerDay()).isEqualTo(500_000);
        assertThat(limits.getTokens().getGlobal().getPerMinute()).isEqualTo(40_000);
        assertThat(limits.getTokens().getGlobal().getPerHour()).isEqualTo(400_000);
        assertThat(limits.getTokens().getGlobal().getPerDay()).isEqualTo(4_000_000);
        assertThat(limits.getInput().getMaxQueryLength()).isEqualTo(10_000);
        assertThat(limits.getInput().getMaxEstimatedInputTokens()).isEqualTo(2_000);
        assertThat(limits.getCache().getMaxSize()).isEqualTo(10_000);
        assertThat(limits.getCache().getExpireDuration()).isEqualTo(Duration.ofHours(1));

        WatchdogProperties watchdog = new WatchdogProperties();
        assertThat(watchdog.isEnabled()).isTrue();
        assertThat(watchdog.getInitialDelay()).isEqualTo(Duration.ofSeconds(60));
        assertThat(watchdog.getInterval()).isEqualTo(Duration.ofSeconds(30));
        assertThat(watchdog.getTimeout()).isEqualTo(Duration.ofSeconds(10));
        assertThat(watchdog.getFailureThreshold()).isEqualTo(3);
        assertThat(watchdog.getOverloadGrace()).isEqualTo(Duration.ofMinutes(10));

        SseCompatProperties sse = new SseCompatProperties();
        assertThat(sse.getSseEndpoint()).isEqualTo("/sse");
        assertThat(sse.getMessageEndpoint()).isEqualTo("/message");
        assertThat(sse.getKeepAliveInterval()).isEqualTo(Duration.ofSeconds(30));
    }
}
