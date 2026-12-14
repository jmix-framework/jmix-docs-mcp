package io.jmix.ai.mcpdocs.watchdog;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.actuate.management.ThreadDumpEndpoint;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.ApplicationListener;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Restarts a server that has stopped answering.
 * <p>
 * Docker's health check only marks such a container unhealthy, and {@code restart: unless-stopped} reacts only to
 * the process exiting. So the application probes itself: it opens a new connection to {@code /livez} on the main
 * port, through the same accept queue, connection limit and request threads as clients. A new connection is used
 * every time, because a reused one would not notice that Tomcat stopped accepting connections.
 * <p>
 * After {@code failure-threshold} consecutive failures it logs the reason and a thread dump, as evidence for the
 * incident, and exits with {@link #EXIT_CODE}; the container restart policy then starts it again. An overloaded
 * server waits longer (see {@link RestartPolicy} and {@link ServerLoad#overloaded()}): every request thread busy, or
 * the connection limit reached by clients that are still connected. A restart would not fix that, only drop every
 * session, and clients would bring the same load back. So it exits only if that lasts {@code overload-grace}.
 */
public class SelfProbeWatchdog implements ApplicationListener<WebServerInitializedEvent>, DisposableBean {

    /** Exit code of a watchdog restart, as reported by {@code docker inspect}. */
    public static final int EXIT_CODE = 2;

    private static final Logger logger = LoggerFactory.getLogger(SelfProbeWatchdog.class);
    private static final String PROBE_PATH = "/livez";
    /** Thread dump chunk size; Loki rejects longer log lines (256 KB by default). */
    private static final int DUMP_CHUNK_CHARS = 64 * 1024;

    private final WatchdogProperties properties;
    private final ProcessTerminator terminator;
    /** Used only from the scheduler thread. */
    private final RestartPolicy policy;
    /** The policy's failure count, for the gauge. */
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
        this.policy = new RestartPolicy(properties.getFailureThreshold(), properties.getOverloadGrace());
        Gauge.builder("mcp.watchdog.consecutive.failures", consecutiveFailures, AtomicInteger::get)
                .description("Consecutive failed self-probes of the main port")
                .register(meterRegistry);
    }

    @Override
    public void onApplicationEvent(WebServerInitializedEvent event) {
        if (event.getApplicationContext().getServerNamespace() != null) {
            return; // the management server, not the one clients use
        }
        int port = event.getWebServer().getPort();
        Supplier<ServerLoad> load = ServerLoad.readerFor(event.getWebServer());
        logger.info("Watchdog: probing http://localhost:{}{} every {} (timeout {}), restart after {} consecutive "
                        + "failures, or after {} if the server is overloaded",
                port, PROBE_PATH, properties.getInterval(), properties.getTimeout(), properties.getFailureThreshold(),
                properties.getOverloadGrace());
        executor.scheduleWithFixedDelay(() -> check(port, load), properties.getInitialDelay().toMillis(),
                properties.getInterval().toMillis(), TimeUnit.MILLISECONDS);
    }

    private void check(int port, Supplier<ServerLoad> loadReader) {
        // Nothing may escape: an exception would cancel all further runs of this scheduled task
        try {
            if (terminating) {
                return;
            }
            String failure = probe(port);
            if (failure == null) {
                int previous = policy.onSuccess();
                consecutiveFailures.set(0);
                if (previous > 0) {
                    logger.warn("Watchdog: probe succeeded again after {} failure(s)", previous);
                }
                return;
            }
            long now = System.nanoTime();
            ServerLoad load = loadReader.get();
            RestartPolicy.Decision decision = policy.onFailure(load, now);
            int failures = policy.failures();
            consecutiveFailures.set(failures);
            Duration failingFor = policy.failingFor(now);
            logger.warn("Watchdog: probe {} of {} failed: {} ({})", failures, properties.getFailureThreshold(),
                    failure, load);
            if (decision == RestartPolicy.Decision.WAIT) {
                return;
            }
            if (decision == RestartPolicy.Decision.WAIT_OVERLOAD) {
                logger.warn("Watchdog: the server has been overloaded during these failures, not broken: every "
                                + "request thread busy (most likely waiting for a slow backend) or the connection "
                                + "limit reached by clients that are still connected. A restart would not help; "
                                + "restarting only if this lasts {} (failing for {})",
                        properties.getOverloadGrace(), failingFor.withNanos(0));
                return;
            }
            terminating = true;
            String reason = failures + " consecutive probe failures over " + failingFor.withNanos(0)
                    + ", last: " + failure + " (" + load + ")";
            terminator.terminate(() -> logDiagnostics(reason));
        } catch (Throwable t) {
            try {
                logger.error("Watchdog: check failed", t);
            } catch (Throwable ignored) {
                // nothing left to do; the next run tries again
            }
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
        while ((b = in.read()) >= 0 && b != '\n' && line.size() < 1024) {
            if (b != '\r') {
                line.write(b);
            }
        }
        return line.toString(StandardCharsets.US_ASCII);
    }

    private static void logDiagnostics(String reason) {
        List<String> chunks = threadDumpChunks(new ThreadDumpEndpoint().textThreadDump());
        logger.error("Watchdog: {}. Exiting with code {} so that the container is restarted. Thread dump follows "
                + "in {} part(s).", reason, EXIT_CODE, chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            logger.error("Watchdog: thread dump part {}/{}\n{}", i + 1, chunks.size(), chunks.get(i));
        }
    }

    /** Splits a jstack-style dump between threads into parts of at most about {@link #DUMP_CHUNK_CHARS}. */
    static List<String> threadDumpChunks(String dump) {
        List<String> chunks = new ArrayList<>();
        StringBuilder chunk = new StringBuilder();
        for (String thread : dump.split("\n{2,}")) {
            if (!chunk.isEmpty() && chunk.length() + thread.length() > DUMP_CHUNK_CHARS) {
                chunks.add(chunk.toString());
                chunk.setLength(0);
            }
            chunk.append(thread).append("\n\n");
        }
        if (!chunk.isEmpty()) {
            chunks.add(chunk.toString());
        }
        return chunks;
    }

    @Override
    public void destroy() {
        executor.shutdownNow();
    }
}
