package io.jmix.ai.mcpdocs.config;

import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerStreamableHttpProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Settings that would break the server fail startup instead. */
class ConfigurationChecksTest {

    private final McpServerCompatibilityConfig config = new McpServerCompatibilityConfig();

    @Test
    void sessionIdleTimeoutMustExceedTheKeepAliveInterval() {
        assertThatThrownBy(() -> config.sessionIdleTimeoutCustomizer(Duration.ofSeconds(30), keepAlive(Duration.ofSeconds(30))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must be longer than spring.ai.mcp.server.streamable-http.keep-alive-interval");

        assertThat(config.sessionIdleTimeoutCustomizer(Duration.ofSeconds(31), keepAlive(Duration.ofSeconds(30))))
                .isNotNull();
        // no keep-alive: nothing to compare with
        assertThat(config.sessionIdleTimeoutCustomizer(Duration.ofSeconds(1), keepAlive(null))).isNotNull();
    }

    @Test
    void keepAliveIntervalAndIdleTimeoutMustBePositive() {
        assertThatThrownBy(() -> config.sessionIdleTimeoutCustomizer(Duration.ofMinutes(30), keepAlive(Duration.ZERO)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("spring.ai.mcp.server.streamable-http.keep-alive-interval must be at least 1ms");
        assertThatThrownBy(() -> config.sessionIdleTimeoutCustomizer(Duration.ZERO, keepAlive(null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("mcp.server.streamable-http.session-idle-timeout must be at least 1ms");
    }

    @Test
    void legacySseKeepAliveMayBeUnsetButNotZero() {
        SseCompatProperties properties = new SseCompatProperties();
        properties.setKeepAliveInterval(null);
        assertThat(properties.getKeepAliveInterval()).isNull();
        assertThatThrownBy(() -> properties.setKeepAliveInterval(Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("mcp.server.sse-compat.keep-alive-interval must be at least 1ms");
    }

    @Test
    void defaultsAreTheProductionLimits() {
        // the README quotes these; application.properties no longer repeats them
        RateLimitProperties properties = new RateLimitProperties();
        assertThat(properties.getIp().getCapacity()).isEqualTo(300);
        assertThat(properties.getIp().getRefillDuration()).isEqualTo(Duration.ofHours(1));
        assertThat(properties.getGlobal().getCapacity()).isEqualTo(800);
        assertThat(properties.getGlobal().getRefillDuration()).isEqualTo(Duration.ofMinutes(1));
        assertThat(new SseCompatProperties().isEnabled()).isTrue();
    }

    private static ObjectProvider<McpServerStreamableHttpProperties> keepAlive(Duration interval) {
        McpServerStreamableHttpProperties properties = new McpServerStreamableHttpProperties();
        if (interval != null) { // unset: Spring AI's setter rejects null
            properties.setKeepAliveInterval(interval);
        }
        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("streamable", properties);
        return beanFactory.getBeanProvider(McpServerStreamableHttpProperties.class);
    }
}
