package io.jmix.ai.mcpdocs.watchdog;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.core.AsyncAppenderBase;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;

/**
 * Ends the process after the diagnostics: closes the application context (graceful shutdown) and exits with
 * {@link SelfProbeWatchdog#EXIT_CODE}. A halt timer bounds the whole sequence: if the diagnostics or the shutdown hang,
 * for example on request threads that never return, the process is halted with the same exit code after
 * {@link #HALT_AFTER}.
 * <p>
 * The halt thread is created at startup and only armed on termination, so a JVM that can no longer create
 * threads still has it.
 */
public class ProcessTerminator {

    /** Diagnostics plus graceful shutdown (30s for open SSE streams) must finish within this, or the JVM is halted. */
    private static final Duration HALT_AFTER = Duration.ofSeconds(60);
    /** The asynchronous console appender of logback-spring.xml. */
    private static final String ASYNC_CONSOLE_APPENDER = "ASYNC_CONSOLE";
    private static final Duration LOG_DRAIN_TIMEOUT = Duration.ofSeconds(5);

    private final ConfigurableApplicationContext context;
    private final CountDownLatch armed = new CountDownLatch(1);

    public ProcessTerminator(ConfigurableApplicationContext context) {
        this.context = context;
        Thread halt = new Thread(() -> {
            try {
                armed.await();
                Thread.sleep(HALT_AFTER);
            } catch (InterruptedException e) {
                return;
            }
            Runtime.getRuntime().halt(SelfProbeWatchdog.EXIT_CODE);
        }, "mcp-watchdog-halt");
        halt.setDaemon(true);
        halt.start();
    }

    /**
     * @param diagnostics logs the evidence for the restart; runs before the process exits and cannot prevent the exit,
     *                    even if it blocks or fails
     */
    public void terminate(Runnable diagnostics) {
        int exitCode = SelfProbeWatchdog.EXIT_CODE;
        armed.countDown();
        try {
            diagnostics.run();
        } catch (Throwable ignored) {
            // the exit matters more than the evidence
        }
        // The console log is asynchronous: give the diagnostics time to reach stdout here, because the halt and
        // out-of-memory paths skip the shutdown hook that would flush the queue
        awaitLogQueueDrained(LOG_DRAIN_TIMEOUT);
        try {
            // A separate thread, because closing the context shuts down the watchdog's own executor. It must not
            // be a daemon (it would inherit that from the watchdog thread): once the context is closed no other
            // non-daemon thread is left, and the JVM would end with exit code 0 before System.exit runs.
            Thread exit = new Thread(() -> System.exit(SpringApplication.exit(context, () -> exitCode)),
                    "mcp-watchdog-exit");
            exit.setDaemon(false);
            exit.start();
        } catch (Throwable e) {
            Runtime.getRuntime().halt(exitCode);
        }
    }

    /** Waits, at most {@code timeout}, until the asynchronous console appender has written out its queue. */
    private static void awaitLogQueueDrained(Duration timeout) {
        try {
            if (LoggerFactory.getILoggerFactory() instanceof LoggerContext loggerContext
                    && loggerContext.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)
                            .getAppender(ASYNC_CONSOLE_APPENDER) instanceof AsyncAppenderBase<?> async) {
                long deadline = System.nanoTime() + timeout.toNanos();
                while (async.getNumberOfElementsInQueue() > 0 && System.nanoTime() < deadline) {
                    Thread.sleep(50);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable ignored) {
            // logging is best effort here
        }
    }
}
