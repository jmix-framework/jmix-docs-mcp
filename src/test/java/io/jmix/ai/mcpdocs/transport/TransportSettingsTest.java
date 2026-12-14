package io.jmix.ai.mcpdocs.transport;

import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerStreamableHttpProperties;
import org.springframework.ai.mcp.server.webmvc.transport.WebMvcStreamableServerTransportProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Transport settings that would break the server fail startup instead. */
class TransportSettingsTest {

    private final McpServerCompatibilityConfig config = new McpServerCompatibilityConfig();

    @Test
    void sessionIdleTimeoutMustExceedTheKeepAliveInterval() {
        assertThatThrownBy(() -> applySessionIdleTimeout(Duration.ofSeconds(30), Duration.ofSeconds(30)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must be longer than spring.ai.mcp.server.streamable-http.keep-alive-interval");
        assertThatCode(() -> applySessionIdleTimeout(Duration.ofSeconds(31), Duration.ofSeconds(30)))
                .doesNotThrowAnyException();
        // no keep-alive: nothing to compare with
        assertThatCode(() -> applySessionIdleTimeout(Duration.ofSeconds(1), null))
                .doesNotThrowAnyException();
    }

    @Test
    void keepAliveIntervalAndIdleTimeoutMustBeAtLeastAMillisecond() {
        assertThatThrownBy(() -> applySessionIdleTimeout(Duration.ofMinutes(30), Duration.ofNanos(500_000)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("spring.ai.mcp.server.streamable-http.keep-alive-interval must be at least 1ms");
        assertThatThrownBy(() -> applySessionIdleTimeout(Duration.ZERO, null))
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

    /** What the Streamable HTTP transport does with these settings when it is built. */
    private void applySessionIdleTimeout(Duration idleTimeout, Duration keepAlive) {
        ObjectProvider<McpServerStreamableHttpProperties> properties = keepAlive != null
                ? streamable(keepAlive)
                : new StaticListableBeanFactory().getBeanProvider(McpServerStreamableHttpProperties.class);
        config.sessionIdleTimeoutCustomizer(idleTimeout, properties).customize(WebMvcStreamableServerTransportProvider.builder());
    }

    private static ObjectProvider<McpServerStreamableHttpProperties> streamable(Duration keepAlive) {
        McpServerStreamableHttpProperties properties = new McpServerStreamableHttpProperties();
        properties.setKeepAliveInterval(keepAlive);
        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("streamable", properties);
        return beanFactory.getBeanProvider(McpServerStreamableHttpProperties.class);
    }
}
