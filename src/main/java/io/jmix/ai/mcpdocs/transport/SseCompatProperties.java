package io.jmix.ai.mcpdocs.transport;

import io.jmix.ai.mcpdocs.SettingChecks;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** The legacy SSE transport, kept for clients that do not support Streamable HTTP. */
@ConfigurationProperties(prefix = "mcp.server.sse-compat")
public class SseCompatProperties {

    private boolean enabled = true;
    private String sseEndpoint = "/sse";
    private String messageEndpoint = "/message";
    /**
     * Interval of MCP ping messages sent over open SSE streams. The SDK opens SSE streams
     * without an async timeout, so without periodic writes a stream whose client has gone
     * away is never detected and its socket stays in CLOSE_WAIT forever.
     * Must be at least 1ms. {@code null} disables keep-alive, which only code can set: an empty property value
     * keeps the default.
     */
    private Duration keepAliveInterval = Duration.ofSeconds(30);

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getSseEndpoint() {
        return sseEndpoint;
    }

    public void setSseEndpoint(String sseEndpoint) {
        this.sseEndpoint = sseEndpoint;
    }

    public String getMessageEndpoint() {
        return messageEndpoint;
    }

    public void setMessageEndpoint(String messageEndpoint) {
        this.messageEndpoint = messageEndpoint;
    }

    public Duration getKeepAliveInterval() {
        return keepAliveInterval;
    }

    public void setKeepAliveInterval(Duration keepAliveInterval) {
        this.keepAliveInterval = keepAliveInterval == null ? null
                : SettingChecks.requirePositive(keepAliveInterval, "mcp.server.sse-compat.keep-alive-interval");
    }
}
