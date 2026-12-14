package io.jmix.ai.mcpdocs.watchdog;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Settings of {@link SelfProbeWatchdog}. With the defaults, a server that stops answering is restarted after
 * about 1.5 to 3 minutes; one whose request threads are all busy only after {@code busy-threads-grace}.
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
    /**
     * How long probes may keep failing while every request thread is busy before the process exits. Busy threads
     * mostly mean tool calls waiting for a slow backend, which a restart does not fix; this is well above the
     * backend timeouts (10s connect + 60s read), so only threads that never come back lead to a restart.
     */
    private Duration busyThreadsGrace = Duration.ofMinutes(10);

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

    public Duration getBusyThreadsGrace() {
        return busyThreadsGrace;
    }

    public void setBusyThreadsGrace(Duration busyThreadsGrace) {
        this.busyThreadsGrace = requirePositive(busyThreadsGrace, "mcp.watchdog.busy-threads-grace");
    }

    /** At least a millisecond: the values are used as millisecond timeouts, where 0 would mean no timeout. */
    private static Duration requirePositive(Duration value, String propertyName) {
        if (value.toMillis() < 1) {
            throw new IllegalArgumentException(propertyName + " must be at least 1ms, but was " + value);
        }
        return value;
    }
}
