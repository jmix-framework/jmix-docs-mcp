package io.jmix.ai.mcpdocs.watchdog;

/**
 * Ends the process with the given exit code after running the diagnostics. A separate bean so that tests can
 * replace it.
 */
@FunctionalInterface
public interface ProcessTerminator {

    /**
     * @param exitCode    the process exit code
     * @param diagnostics logs the evidence for the restart; runs before the process exits and must not be able
     *                    to prevent the exit, even if it blocks or fails
     */
    void terminate(int exitCode, Runnable diagnostics);
}
