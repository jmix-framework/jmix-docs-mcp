package io.jmix.ai.mcpdocs.search;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

import static io.jmix.ai.mcpdocs.config.SettingChecks.requirePositive;

/**
 * The docs backend ({@code jmix.ai.backend.*}). The URL has no default: {@code application.properties} takes it from
 * {@code JMIX_AI_BACKEND_URL}. The timeouts must be at least a millisecond, because zero would mean "wait forever".
 */
@ConfigurationProperties(prefix = "jmix.ai.backend")
public class DocsBackendProperties {

    private String url;
    private Duration connectTimeout = Duration.ofSeconds(10);
    /** How long one read may wait for data; a slow backend holds a request thread for up to this long. */
    private Duration readTimeout = Duration.ofSeconds(60);

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public Duration getConnectTimeout() {
        return connectTimeout;
    }

    public void setConnectTimeout(Duration connectTimeout) {
        this.connectTimeout = requirePositive(connectTimeout, "jmix.ai.backend.connect-timeout");
    }

    public Duration getReadTimeout() {
        return readTimeout;
    }

    public void setReadTimeout(Duration readTimeout) {
        this.readTimeout = requirePositive(readTimeout, "jmix.ai.backend.read-timeout");
    }
}
