package io.jmix.ai.mcpdocs.watchdog;

/** What {@link RestartPolicy} decides after a failed probe. */
public enum RestartDecision {
    /** Fewer failures than the threshold so far. */
    WAIT,
    /** The server is overloaded, not broken, and the grace has not run out. */
    WAIT_OVERLOAD,
    RESTART
}
