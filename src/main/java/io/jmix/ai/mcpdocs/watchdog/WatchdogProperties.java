package io.jmix.ai.mcpdocs.watchdog;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Settings of {@link SelfProbeWatchdog}. With the defaults, a server that stops answering is restarted
 * after about initial delay + 3 x (interval + up to 2 x timeout).
 */
@ConfigurationProperties(prefix = "mcp.watchdog")
public class WatchdogProperties {

    private boolean enabled = true;
    /** Time after startup before the first probe. */
    private Duration initialDelay = Duration.ofSeconds(60);
    /** Pause between probes. */
    private Duration interval = Duration.ofSeconds(30);
    /** Connect timeout and read timeout of one probe. */
    private Duration timeout = Duration.ofSeconds(10);
    /** Consecutive failed probes after which the process exits. */
    private int failureThreshold = 3;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Duration getInitialDelay() {
        return initialDelay;
    }

    public void setInitialDelay(Duration initialDelay) {
        if (initialDelay.isNegative()) {
            throw new IllegalArgumentException("mcp.watchdog.initial-delay must not be negative, but was " + initialDelay);
        }
        this.initialDelay = initialDelay;
    }

    public Duration getInterval() {
        return interval;
    }

    public void setInterval(Duration interval) {
        this.interval = requirePositive(interval, "mcp.watchdog.interval");
    }

    public Duration getTimeout() {
        return timeout;
    }

    public void setTimeout(Duration timeout) {
        this.timeout = requirePositive(timeout, "mcp.watchdog.timeout");
    }

    public int getFailureThreshold() {
        return failureThreshold;
    }

    public void setFailureThreshold(int failureThreshold) {
        if (failureThreshold < 1) {
            throw new IllegalArgumentException("mcp.watchdog.failure-threshold must be at least 1, but was " + failureThreshold);
        }
        this.failureThreshold = failureThreshold;
    }

    private static Duration requirePositive(Duration value, String propertyName) {
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(propertyName + " must be positive, but was " + value);
        }
        return value;
    }
}
