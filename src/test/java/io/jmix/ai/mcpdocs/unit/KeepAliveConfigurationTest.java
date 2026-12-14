package io.jmix.ai.mcpdocs.unit;

import io.jmix.ai.mcpdocs.transport.SseCompatProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The shipped configuration must enable keep-alive on both MCP transports: without it, SSE streams of clients
 * that are gone are never detected and their sockets leak in CLOSE-WAIT (#12). The e2e leak test sets its own
 * short interval, so this test guards the production values.
 */
class KeepAliveConfigurationTest {

    @Test
    void shippedConfigurationEnablesKeepAliveOnBothTransports() throws Exception {
        Binder binder = new Binder(new MapConfigurationPropertySource(
                PropertiesLoaderUtils.loadProperties(new ClassPathResource("application.properties"))));

        // Spring AI has no default for the Streamable HTTP interval: unset means no keep-alive
        Duration streamable = binder.bind("spring.ai.mcp.server.streamable-http.keep-alive-interval", Duration.class)
                .orElse(null);
        assertThat(streamable).as("Streamable HTTP keep-alive interval").isNotNull().isPositive();

        SseCompatProperties sseCompat = binder.bind("mcp.server.sse-compat", SseCompatProperties.class)
                .orElseGet(SseCompatProperties::new);
        assertThat(sseCompat.getKeepAliveInterval()).as("legacy SSE keep-alive interval").isNotNull().isPositive();
    }
}
