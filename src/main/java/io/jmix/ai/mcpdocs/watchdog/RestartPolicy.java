package io.jmix.ai.mcpdocs.watchdog;

import java.time.Duration;

/**
 * Decides, from a streak of failed probes, whether to restart now, wait for more failures, or wait out an overload.
 * Time is passed in, so the decisions can be tested without waiting. Not thread-safe: the watchdog calls it from its
 * single scheduler thread.
 * <p>
 * A broken server is restarted after {@code failureThreshold} consecutive failures. If the server looked overloaded
 * on any failure of the streak (see {@link ServerLoad#overloaded()}), it is restarted only once the streak has lasted
 * {@code overloadGrace}: one sample that looks like a leak, for example right after many clients disconnected at
 * once, is not enough to drop every session of a busy server.
 */
final class RestartPolicy {

    enum Decision {
        /** Fewer failures than the threshold so far. */
        WAIT,
        /** The server is overloaded, not broken, and the grace has not run out. */
        WAIT_OVERLOAD,
        RESTART
    }

    private final int failureThreshold;
    private final Duration overloadGrace;

    private int failures;
    private long failingSinceNanos;
    private boolean overloadSeen;

    RestartPolicy(int failureThreshold, Duration overloadGrace) {
        this.failureThreshold = failureThreshold;
        this.overloadGrace = overloadGrace;
    }

    /** A probe succeeded: the streak ends. Returns how many failures it had. */
    int onSuccess() {
        int previous = failures;
        failures = 0;
        overloadSeen = false;
        return previous;
    }

    /**
     * A probe failed.
     *
     * @param load      the server's load at this failure, or {@code null} if unknown
     * @param nowNanos  the current {@link System#nanoTime()}
     */
    Decision onFailure(ServerLoad load, long nowNanos) {
        if (failures++ == 0) {
            failingSinceNanos = nowNanos;
        }
        if (load != null && load.overloaded()) {
            overloadSeen = true;
        }
        if (failures < failureThreshold) {
            return Decision.WAIT;
        }
        if (overloadSeen && failingFor(nowNanos).compareTo(overloadGrace) < 0) {
            return Decision.WAIT_OVERLOAD;
        }
        return Decision.RESTART;
    }

    int failures() {
        return failures;
    }

    Duration failingFor(long nowNanos) {
        return failures == 0 ? Duration.ZERO : Duration.ofNanos(nowNanos - failingSinceNanos);
    }
}
