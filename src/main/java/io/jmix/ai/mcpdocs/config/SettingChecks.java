package io.jmix.ai.mcpdocs.config;

import java.time.Duration;

/** Startup checks of setting values, named after the setting so that a bad value is easy to find. */
public final class SettingChecks {

    private SettingChecks() {
    }

    /**
     * Requires at least a millisecond. Zero would mean "no timeout" to the socket and executor APIs these values go
     * to, or make a periodic task spin.
     *
     * @throws IllegalArgumentException naming {@code setting} if {@code value} is null or shorter than 1ms
     */
    public static Duration requirePositive(Duration value, String setting) {
        if (value == null || value.toMillis() < 1) {
            throw new IllegalArgumentException(setting + " must be at least 1ms, but was " + value);
        }
        return value;
    }

    /** @throws IllegalArgumentException naming {@code setting} if {@code value} is not positive */
    public static int requirePositive(int value, String setting) {
        if (value < 1) {
            throw new IllegalArgumentException(setting + " must be positive, but was " + value);
        }
        return value;
    }
}
