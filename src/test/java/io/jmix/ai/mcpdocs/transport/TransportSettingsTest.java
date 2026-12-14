package io.jmix.ai.mcpdocs.transport;

import io.jmix.ai.mcpdocs.McpDocsApplication;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Transport settings that would break the server stop the startup instead. */
class TransportSettingsTest {

    @Test
    void sessionIdleTimeoutMustExceedTheKeepAliveInterval() {
        assertThatThrownBy(() -> start("spring.ai.mcp.server.streamable-http.keep-alive-interval=30s",
                "mcp.server.streamable-http.session-idle-timeout=30s"))
                .rootCause()
                .hasMessage("mcp.server.streamable-http.session-idle-timeout (PT30S) must be longer than "
                        + "spring.ai.mcp.server.streamable-http.keep-alive-interval (PT30S)");
    }

    @Test
    void keepAliveIntervalAndIdleTimeoutMustBeAtLeastAMillisecond() {
        assertThatThrownBy(() -> start("spring.ai.mcp.server.streamable-http.keep-alive-interval=0s"))
                .rootCause()
                .hasMessage("spring.ai.mcp.server.streamable-http.keep-alive-interval must be at least 1ms, but was PT0S");
        assertThatThrownBy(() -> start("mcp.server.streamable-http.session-idle-timeout=0s"))
                .rootCause()
                .hasMessage("mcp.server.streamable-http.session-idle-timeout must be at least 1ms, but was PT0S");
        assertThatThrownBy(() -> start("mcp.server.sse-compat.keep-alive-interval=0s"))
                .rootCause()
                .hasMessage("mcp.server.sse-compat.keep-alive-interval must be at least 1ms, but was PT0S");
    }

    @Test
    void otherProtocolsIgnoreTheStreamableSettings() {
        // no Streamable HTTP transport is built, so its idle timeout is not checked against the keep-alive
        try (ConfigurableApplicationContext context = start("spring.ai.mcp.server.protocol=STATELESS",
                "mcp.server.streamable-http.session-idle-timeout=1s")) {
            assertThat(context.isActive()).isTrue();
        }
    }

    /** Starts the application with {@code properties} as command-line arguments, so that they override its files. */
    private static ConfigurableApplicationContext start(String... properties) {
        String[] args = Arrays.stream(properties).map(property -> "--" + property).toArray(String[]::new);
        return new SpringApplicationBuilder(McpDocsApplication.class)
                .profiles("test")
                .properties("server.port=0", "management.server.port=0")
                .run(args);
    }
}
