package io.jmix.ai.mcpdocs.e2e;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.test.context.ActiveProfiles;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Metrics are served on the management port only, which is not published, while liveness, readiness and health
 * stay on the main port for the Docker health check, the watchdog and existing monitors.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class MonitoringE2ETest extends BaseE2ETest {

    @LocalManagementPort
    private int managementPort;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    @Test
    void probesAreOnMainPortAndMetricsAreNot() throws Exception {
        assertThat(get(port, "/livez").statusCode()).isEqualTo(200);
        assertThat(get(port, "/readyz").statusCode()).isEqualTo(200);
        // kept for monitors set up before actuator moved to the management port
        assertThat(get(port, "/actuator/health").statusCode()).isEqualTo(200);
        assertThat(get(port, "/actuator/prometheus").statusCode()).isEqualTo(404);
        assertThat(get(port, "/actuator").statusCode()).isEqualTo(404);
    }

    @Test
    void prometheusExposesTomcatMetricsOfMainConnector() throws Exception {
        assertThat(managementPort).isNotEqualTo(port);

        HttpResponse<String> response = get(managementPort, "/actuator/prometheus");

        assertThat(response.statusCode()).isEqualTo(200);
        // The connector is named after its port (http-nio-8080); with a random port it is http-nio-auto-N
        assertThat(response.body())
                .containsPattern("tomcat_connections_current_connections\\{application=\"mcp-docs\",name=\"http-nio-[^\"]+\"} ")
                .containsPattern("tomcat_threads_busy_threads\\{application=\"mcp-docs\",name=\"http-nio-[^\"]+\"} ")
                // the configured limits of the main connector (application.properties)
                .containsPattern("tomcat_connections_config_max_connections\\{application=\"mcp-docs\",name=\"http-nio-[^\"]+\"} 3000.0")
                .containsPattern("tomcat_threads_config_max_threads\\{application=\"mcp-docs\",name=\"http-nio-[^\"]+\"} 200.0")
                .contains("mcp_tcp_close_wait_connections{application=\"mcp-docs\"}")
                // every refusal reason is exported from the start, at zero
                .contains("mcp_tool_refusals_total{application=\"mcp-docs\",reason=\"global_request_limit\"} 0.0");
    }

    private HttpResponse<String> get(int targetPort, String path) throws Exception {
        return httpClient.send(HttpRequest.newBuilder(URI.create("http://localhost:" + targetPort + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
