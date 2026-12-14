package io.jmix.ai.mcpdocs.search;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * The docs backend ({@code jmix.ai.backend.*}). The URL comes from {@code JMIX_AI_BACKEND_URL} through
 * {@code application.properties}.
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
        this.connectTimeout = connectTimeout;
    }

    public Duration getReadTimeout() {
        return readTimeout;
    }

    public void setReadTimeout(Duration readTimeout) {
        this.readTimeout = readTimeout;
    }
}
