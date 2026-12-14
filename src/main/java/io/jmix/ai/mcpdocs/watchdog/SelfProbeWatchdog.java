package io.jmix.ai.mcpdocs.watchdog;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.ApplicationListener;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Restarts a server that has stopped answering (#12, #18).
 * <p>
 * Docker's health check only marks such a container unhealthy, and {@code restart: unless-stopped} reacts only to
 * the process exiting. So the application probes itself: it opens a new connection to {@code /livez} on the main
 * port, through the same Tomcat connector, accept queue and request threads as clients. A new connection is used
 * every time, because a reused one would not notice that Tomcat stopped accepting connections. After
 * {@code failure-threshold} consecutive failures it logs a thread dump, as evidence for the incident, and exits
 * with {@link #EXIT_CODE}; the container restart policy then starts it again.
 */
public class SelfProbeWatchdog implements ApplicationListener<WebServerInitializedEvent>, DisposableBean {

    /** Exit code of a watchdog restart, as reported by {@code docker inspect}. */
    public static final int EXIT_CODE = 2;

    private static final Logger logger = LoggerFactory.getLogger(SelfProbeWatchdog.class);
    private static final String PROBE_PATH = "/livez";

    private final WatchdogProperties properties;
    private final ProcessTerminator terminator;
    private final AtomicInteger consecutiveFailures = new AtomicInteger();
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "mcp-watchdog");
        thread.setDaemon(true);
        return thread;
    });
    private volatile boolean terminating;

    public SelfProbeWatchdog(WatchdogProperties properties, ProcessTerminator terminator, MeterRegistry meterRegistry) {
        this.properties = properties;
        this.terminator = terminator;
        Gauge.builder("mcp.watchdog.consecutive.failures", consecutiveFailures, AtomicInteger::get)
                .description("Consecutive failed self-probes; the process restarts when it reaches the threshold")
                .register(meterRegistry);
    }

    @Override
    public void onApplicationEvent(WebServerInitializedEvent event) {
        if (event.getApplicationContext().getServerNamespace() != null) {
            return; // the management server, not the one clients use
        }
        int port = event.getWebServer().getPort();
        logger.info("Watchdog: probing http://localhost:{}{} every {} (timeout {}), restart after {} consecutive failures",
                port, PROBE_PATH, properties.getInterval(), properties.getTimeout(), properties.getFailureThreshold());
        executor.scheduleWithFixedDelay(() -> check(port), properties.getInitialDelay().toMillis(),
                properties.getInterval().toMillis(), TimeUnit.MILLISECONDS);
    }

    private void check(int port) {
        if (terminating) {
            return;
        }
        String failure;
        try {
            failure = probe(port);
        } catch (RuntimeException e) {
            failure = e.toString();
        }
        if (failure == null) {
            int previous = consecutiveFailures.getAndSet(0);
            if (previous > 0) {
                logger.warn("Watchdog: probe succeeded again after {} failure(s)", previous);
            }
            return;
        }
        int failures = consecutiveFailures.incrementAndGet();
        logger.warn("Watchdog: probe {} of {} failed: {}", failures, properties.getFailureThreshold(), failure);
        if (failures >= properties.getFailureThreshold()) {
            terminating = true;
            logger.error("Watchdog: {} consecutive probe failures, exiting with code {} so that the container is restarted. "
                    + "Thread dump:\n{}", failures, EXIT_CODE, threadDump());
            terminator.terminate(EXIT_CODE);
        }
    }

    /** Returns {@code null} if the server answered 200, otherwise what went wrong. */
    private String probe(int port) {
        int timeoutMillis = (int) properties.getTimeout().toMillis();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), timeoutMillis);
            socket.setSoTimeout(timeoutMillis);
            socket.getOutputStream().write(("GET " + PROBE_PATH + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            String statusLine = readLine(socket.getInputStream());
            return statusLine.startsWith("HTTP/1.1 200") ? null : "unexpected response: " + statusLine;
        } catch (IOException e) {
            return e.toString();
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) >= 0 && b != '\n') {
            if (b != '\r') {
                line.write(b);
            }
        }
        return line.toString(StandardCharsets.US_ASCII);
    }

    static String threadDump() {
        StringBuilder dump = new StringBuilder();
        for (Map.Entry<Thread, StackTraceElement[]> entry : Thread.getAllStackTraces().entrySet()) {
            Thread thread = entry.getKey();
            dump.append('"').append(thread.getName()).append("\" ").append(thread.getState()).append('\n');
            for (StackTraceElement frame : entry.getValue()) {
                dump.append("\tat ").append(frame).append('\n');
            }
            dump.append('\n');
        }
        return dump.toString();
    }

    @Override
    public void destroy() {
        executor.shutdownNow();
    }
}
