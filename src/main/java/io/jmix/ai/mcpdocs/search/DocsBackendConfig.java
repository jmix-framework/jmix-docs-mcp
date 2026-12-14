package io.jmix.ai.mcpdocs.search;

import io.micrometer.observation.ObservationRegistry;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** The HTTP client for the docs backend. */
@Configuration
@EnableConfigurationProperties(DocsBackendProperties.class)
public class DocsBackendConfig {

    /**
     * The observation registry gives backend calls the standard {@code http.client.requests} metrics (status,
     * outcome, duration), so backend failures are visible in Prometheus.
     */
    @Bean
    public RestClient jmixAiRestClient(DocsBackendProperties backend, ObservationRegistry observationRegistry) {
        // a setter check would miss a URL that is not set at all
        if (backend.getUrl() == null || backend.getUrl().isBlank()) {
            throw new IllegalStateException("jmix.ai.backend.url must be set");
        }
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(backend.getConnectTimeout());
        requestFactory.setReadTimeout(backend.getReadTimeout());
        return RestClient.builder()
                .baseUrl(backend.getUrl())
                .requestFactory(requestFactory)
                .observationRegistry(observationRegistry)
                .build();
    }
}
