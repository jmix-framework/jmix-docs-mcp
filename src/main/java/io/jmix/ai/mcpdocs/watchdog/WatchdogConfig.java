package io.jmix.ai.mcpdocs.watchdog;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

@Configuration
@EnableConfigurationProperties(WatchdogProperties.class)
@ConditionalOnBooleanProperty(name = "mcp.watchdog.enabled", matchIfMissing = true)
public class WatchdogConfig {

    /** How long a graceful shutdown may take before the process is halted. */
    private static final Duration HALT_AFTER = Duration.ofSeconds(60);

    @Bean
    SelfProbeWatchdog selfProbeWatchdog(WatchdogProperties properties, ProcessTerminator terminator,
                                        MeterRegistry meterRegistry) {
        return new SelfProbeWatchdog(properties, terminator, meterRegistry);
    }

    /**
     * Closes the application context (graceful shutdown) and exits. If that hangs, for example on request
     * threads that never return, the process is halted after {@link #HALT_AFTER}.
     */
    @Bean
    ProcessTerminator processTerminator(ConfigurableApplicationContext context) {
        return exitCode -> {
            Thread halt = new Thread(() -> {
                try {
                    Thread.sleep(HALT_AFTER);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                Runtime.getRuntime().halt(exitCode);
            }, "mcp-watchdog-halt");
            halt.setDaemon(true);
            halt.start();
            // A separate thread, because closing the context shuts down the watchdog's own executor. It must not
            // be a daemon (it would inherit that from the watchdog thread): once the context is closed no other
            // non-daemon thread is left, and the JVM would end with exit code 0 before System.exit runs.
            Thread exit = new Thread(() -> System.exit(SpringApplication.exit(context, () -> exitCode)),
                    "mcp-watchdog-exit");
            exit.setDaemon(false);
            exit.start();
        };
    }
}
