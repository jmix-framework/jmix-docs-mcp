package io.jmix.ai.mcpdocs.watchdog;

import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;

/**
 * Closes the application context (graceful shutdown) and exits. A halt timer bounds the whole sequence: if the
 * diagnostics or the shutdown hang, for example on request threads that never return or on a blocked log output,
 * the process is halted with the same exit code after {@code haltAfter}.
 * <p>
 * The halt thread is created at startup and only armed on termination, so a JVM that can no longer create
 * threads still has it.
 */
class ExitingProcessTerminator implements ProcessTerminator {

    private final ConfigurableApplicationContext context;
    private final CountDownLatch armed = new CountDownLatch(1);
    private volatile int haltExitCode = 1;

    ExitingProcessTerminator(ConfigurableApplicationContext context, Duration haltAfter) {
        this.context = context;
        Thread halt = new Thread(() -> {
            try {
                armed.await();
                Thread.sleep(haltAfter);
            } catch (InterruptedException e) {
                return;
            }
            Runtime.getRuntime().halt(haltExitCode);
        }, "mcp-watchdog-halt");
        halt.setDaemon(true);
        halt.start();
    }

    @Override
    public void terminate(int exitCode, Runnable diagnostics) {
        haltExitCode = exitCode;
        armed.countDown();
        try {
            diagnostics.run();
        } catch (Throwable ignored) {
            // the exit matters more than the evidence
        }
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
}
