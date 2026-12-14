package io.jmix.ai.mcpdocs.config;

import io.jmix.ai.mcpdocs.admission.RateLimitProperties;
import io.jmix.ai.mcpdocs.watchdog.WatchdogProperties;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerStreamableHttpProperties;
import org.springframework.ai.mcp.server.webmvc.transport.WebMvcStreamableServerTransportProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Settings that would break the server fail startup instead, and the defaults are the documented ones. */
class ConfigurationChecksTest {

    private final McpServerCompatibilityConfig config = new McpServerCompatibilityConfig();

    @Test
    void sessionIdleTimeoutMustExceedTheKeepAliveInterval() {
        assertThatThrownBy(() -> McpServerCompatibilityConfig.checkSessionIdleTimeout(Duration.ofSeconds(30), Duration.ofSeconds(30)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must be longer than spring.ai.mcp.server.streamable-http.keep-alive-interval");
        assertThatCode(() -> McpServerCompatibilityConfig.checkSessionIdleTimeout(Duration.ofSeconds(31), Duration.ofSeconds(30)))
                .doesNotThrowAnyException();
        // no keep-alive: nothing to compare with
        assertThatCode(() -> McpServerCompatibilityConfig.checkSessionIdleTimeout(Duration.ofSeconds(1), null))
                .doesNotThrowAnyException();
    }

    @Test
    void keepAliveIntervalAndIdleTimeoutMustBeAtLeastAMillisecond() {
        assertThatThrownBy(() -> McpServerCompatibilityConfig.checkSessionIdleTimeout(Duration.ofMinutes(30), Duration.ofNanos(500_000)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("spring.ai.mcp.server.streamable-http.keep-alive-interval must be at least 1ms");
        assertThatThrownBy(() -> McpServerCompatibilityConfig.checkSessionIdleTimeout(Duration.ZERO, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("mcp.server.streamable-http.session-idle-timeout must be at least 1ms");
    }

    @Test
    void checksRunOnlyWhenTheStreamableTransportIsBuilt() {
        // Creating the customizer checks nothing: with another protocol the Streamable settings are not used
        var customizer = config.sessionIdleTimeoutCustomizer(Duration.ofSeconds(20), streamable(Duration.ofSeconds(30)));

        assertThatThrownBy(() -> customizer.customize(WebMvcStreamableServerTransportProvider.builder()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must be longer than");
        // no Streamable properties bean at all: only the idle timeout itself is checked
        assertThatCode(() -> config.sessionIdleTimeoutCustomizer(Duration.ofSeconds(20), new StaticListableBeanFactory()
                .getBeanProvider(McpServerStreamableHttpProperties.class))
                .customize(WebMvcStreamableServerTransportProvider.builder()))
                .doesNotThrowAnyException();
    }

    @Test
    void legacySseKeepAliveMustBeAtLeastAMillisecond() {
        SseCompatProperties properties = new SseCompatProperties();
        assertThatThrownBy(() -> properties.setKeepAliveInterval(Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("mcp.server.sse-compat.keep-alive-interval must be at least 1ms");
        properties.setKeepAliveInterval(Duration.ofMillis(1));
        assertThat(properties.getKeepAliveInterval()).isEqualTo(Duration.ofMillis(1));
    }

    @Test
    void defaultsAreTheDocumentedOnes() {
        // README, "Operations > Settings" lists these; tests override every rate limit, so only this test reads them
        RateLimitProperties limits = new RateLimitProperties();
        assertThat(limits.getIp().getCapacity()).isEqualTo(300);
        assertThat(limits.getIp().getRefillTokens()).isEqualTo(300);
        assertThat(limits.getIp().getRefillDuration()).isEqualTo(Duration.ofHours(1));
        assertThat(limits.getGlobal().getCapacity()).isEqualTo(800);
        assertThat(limits.getGlobal().getRefillTokens()).isEqualTo(800);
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

    private static ObjectProvider<McpServerStreamableHttpProperties> streamable(Duration keepAlive) {
        McpServerStreamableHttpProperties properties = new McpServerStreamableHttpProperties();
        properties.setKeepAliveInterval(keepAlive);
        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("streamable", properties);
        return beanFactory.getBeanProvider(McpServerStreamableHttpProperties.class);
    }
}
