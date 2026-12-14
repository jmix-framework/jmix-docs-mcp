package io.jmix.ai.mcpdocs.search;

import io.micrometer.observation.ObservationRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;

@Configuration
/** The HTTP client for the docs backend. */
public class DocsBackendConfig {

    @Value("${jmix.ai.backend.url}")
    private String backendUrl;

    @Value("${jmix.ai.backend.connect-timeout:10s}")
    private Duration connectTimeout;

    @Value("${jmix.ai.backend.read-timeout:60s}")
    private Duration readTimeout;

    /**
     * The observation registry gives backend calls the standard {@code http.client.requests} metrics (status,
     * outcome, duration), so backend failures are visible in Prometheus.
     */
    @Bean
    public RestClient jmixAiRestClient(ObservationRegistry observationRegistry) {
        return RestClient.builder()
                .baseUrl(backendUrl)
                .requestFactory(clientHttpRequestFactory())
                .observationRegistry(observationRegistry)
                .build();
    }

    private ClientHttpRequestFactory clientHttpRequestFactory() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeout);
        factory.setReadTimeout(readTimeout);
        return factory;
    }
}