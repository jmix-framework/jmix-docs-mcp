package io.jmix.ai.mcpdocs.config;

import java.time.Duration;

/** Checks of duration settings, shared by the configuration classes. */
public final class DurationSettings {

    private DurationSettings() {
    }

    /**
     * Requires at least a millisecond. Zero would mean "no timeout" to the socket and executor APIs these values go
     * to, or make a periodic task spin.
     *
     * @throws IllegalArgumentException naming {@code propertyName} if {@code value} is null or shorter than 1ms
     */
    public static Duration requirePositive(Duration value, String propertyName) {
        if (value == null || value.toMillis() < 1) {
            throw new IllegalArgumentException(propertyName + " must be at least 1ms, but was " + value);
        }
        return value;
    }
}
