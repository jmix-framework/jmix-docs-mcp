package io.jmix.ai.mcpdocs.watchdog;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(WatchdogProperties.class)
@ConditionalOnBooleanProperty(name = "mcp.watchdog.enabled", matchIfMissing = true)
public class WatchdogConfig {

    @Bean
    public SelfProbeWatchdog selfProbeWatchdog(WatchdogProperties properties, ProcessTerminator terminator,
                                               MeterRegistry meterRegistry) {
        return new SelfProbeWatchdog(properties, terminator, meterRegistry);
    }

    @Bean
    public ProcessTerminator processTerminator(ConfigurableApplicationContext context) {
        return new ProcessTerminator(context);
    }
}
