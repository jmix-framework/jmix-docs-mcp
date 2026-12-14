package io.jmix.ai.mcpdocs.watchdog;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Publishes {@code mcp_tcp_close_wait_connections}: the sockets of the main port in CLOSE-WAIT, the signature of
 * the #12 leak (clients gone, server never noticed). Read from {@code /proc/net/tcp} and {@code /proc/net/tcp6} of
 * the container's own network namespace, which a host-level node_exporter does not see. NaN where those files do
 * not exist (not Linux).
 */
@Component
class CloseWaitMetrics implements ApplicationListener<WebServerInitializedEvent> {

    private static final List<Path> TCP_TABLES = List.of(Path.of("/proc/net/tcp"), Path.of("/proc/net/tcp6"));
    private static final String CLOSE_WAIT = "08";

    private final MeterRegistry meterRegistry;

    CloseWaitMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    @Override
    public void onApplicationEvent(WebServerInitializedEvent event) {
        if (event.getApplicationContext().getServerNamespace() != null) {
            return; // the management server
        }
        int port = event.getWebServer().getPort();
        Gauge.builder("mcp.tcp.close.wait.connections", () -> countCloseWait(port))
                .description("Sockets of the main port in CLOSE-WAIT state")
                .register(meterRegistry);
    }

    private static double countCloseWait(int port) {
        long count = 0;
        boolean readAny = false;
        for (Path table : TCP_TABLES) {
            try {
                count += countCloseWait(Files.readAllLines(table), port);
                readAny = true;
            } catch (IOException | RuntimeException e) {
                // not Linux, or no IPv6
            }
        }
        return readAny ? count : Double.NaN;
    }

    /**
     * Counts rows of a {@code /proc/net/tcp} table whose local port is {@code port} and whose state is CLOSE-WAIT.
     * Row format: {@code sl local_address rem_address st ...}, addresses as {@code HEXIP:HEXPORT}.
     */
    static long countCloseWait(List<String> lines, int port) {
        long count = 0;
        for (String line : lines) {
            String[] fields = line.trim().split("\\s+");
            if (fields.length < 4 || !fields[0].endsWith(":")) {
                continue; // header
            }
            String local = fields[1];
            int colon = local.lastIndexOf(':');
            if (colon > 0 && Integer.parseInt(local.substring(colon + 1), 16) == port && CLOSE_WAIT.equals(fields[3])) {
                count++;
            }
        }
        return count;
    }
}
