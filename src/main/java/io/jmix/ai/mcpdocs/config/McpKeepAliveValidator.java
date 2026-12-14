package io.jmix.ai.mcpdocs.config;

import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerStreamableHttpProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Fails startup on a zero or negative MCP keep-alive interval. The SDK passes the interval to
 * {@code Flux.interval} unchecked, and a zero period would make the keep-alive scheduler spin.
 */
@Component
public class McpKeepAliveValidator {

    public McpKeepAliveValidator(ObjectProvider<McpServerStreamableHttpProperties> streamableProperties) {
        streamableProperties.ifAvailable(properties -> requirePositive(properties.getKeepAliveInterval(),
                "spring.ai.mcp.server.streamable-http.keep-alive-interval"));
    }

    static void requirePositive(Duration interval, String propertyName) {
        if (interval != null && (interval.isZero() || interval.isNegative())) {
            throw new IllegalArgumentException(propertyName + " must be positive or unset, but was " + interval);
        }
    }
}
