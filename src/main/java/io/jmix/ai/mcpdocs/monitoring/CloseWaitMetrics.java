package io.jmix.ai.mcpdocs.monitoring;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.stereotype.Component;

/**
 * Publishes {@code mcp_tcp_close_wait_connections}: the sockets of the main port in CLOSE-WAIT, the signature of
 * leaked SSE streams (clients gone, server never noticed). NaN where it cannot be read (not Linux).
 */
@Component
public class CloseWaitMetrics implements ApplicationListener<WebServerInitializedEvent> {

    private final MeterRegistry meterRegistry;

    public CloseWaitMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    @Override
    public void onApplicationEvent(WebServerInitializedEvent event) {
        if (event.getApplicationContext().getServerNamespace() != null) {
            return; // the management server
        }
        int port = event.getWebServer().getPort();
        Gauge.builder("mcp.tcp.close.wait.connections", () -> {
                    long count = TcpConnectionStates.closeWaitCount(port);
                    return count < 0 ? Double.NaN : count;
                })
                .description("Sockets of the main port in CLOSE-WAIT state")
                .register(meterRegistry);
    }
}
