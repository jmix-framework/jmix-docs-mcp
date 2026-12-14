package io.jmix.ai.mcpdocs.watchdog;

/**
 * Ends the process with the given exit code. A separate bean so that tests can replace it.
 */
@FunctionalInterface
public interface ProcessTerminator {

    void terminate(int exitCode);
}
