package io.jmix.ai.mcpdocs.unit;

import io.jmix.ai.mcpdocs.config.SseStreamLifetimeFilter;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SseStreamLifetimeFilterTest {

    private static final Duration KEEP_ALIVE = Duration.ofSeconds(30);

    @Test
    void acceptsLifetimeLongerThanKeepAlive() {
        assertThatCode(() -> filter(Duration.ofMinutes(30), KEEP_ALIVE, null, KEEP_ALIVE)).doesNotThrowAnyException();
        assertThatCode(() -> filter(Duration.ofMinutes(30), KEEP_ALIVE, Duration.ofHours(24), KEEP_ALIVE))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsLifetimeNotLongerThanKeepAlive() {
        // Without a ping written first, the stream would end with an error status instead of a clean end
        assertThatThrownBy(() -> filter(Duration.ofSeconds(30), KEEP_ALIVE, null, KEEP_ALIVE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("listening-stream-max-lifetime");
        assertThatThrownBy(() -> filter(Duration.ofMinutes(30), KEEP_ALIVE, Duration.ofSeconds(10), KEEP_ALIVE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("sse-compat.stream-max-lifetime");
    }

    @Test
    void rejectsLifetimeWithoutKeepAlive() {
        assertThatThrownBy(() -> filter(Duration.ofMinutes(30), null, null, KEEP_ALIVE))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsNonPositiveLifetime() {
        assertThatThrownBy(() -> filter(Duration.ZERO, KEEP_ALIVE, null, KEEP_ALIVE))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static SseStreamLifetimeFilter filter(Duration listeningLifetime, Duration listeningKeepAlive,
                                                  Duration sseLifetime, Duration sseKeepAlive) {
        return new SseStreamLifetimeFilter("/mcp", listeningLifetime, "/sse", sseLifetime,
                listeningKeepAlive, sseKeepAlive);
    }
}
