package io.jmix.ai.mcpdocs.watchdog;

import io.micrometer.core.instrument.MeterRegistry;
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

    /** Diagnostics plus graceful shutdown (30s for open SSE streams) must finish within this, or the JVM is halted. */
    private static final Duration HALT_AFTER = Duration.ofSeconds(60);

    @Bean
    public SelfProbeWatchdog selfProbeWatchdog(WatchdogProperties properties, ProcessTerminator terminator,
                                               MeterRegistry meterRegistry) {
        return new SelfProbeWatchdog(properties, terminator, meterRegistry);
    }

    @Bean
    public ProcessTerminator processTerminator(ConfigurableApplicationContext context) {
        return new ExitingProcessTerminator(context, HALT_AFTER);
    }
}
