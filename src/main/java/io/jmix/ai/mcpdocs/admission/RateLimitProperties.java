package io.jmix.ai.mcpdocs.admission;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

import static io.jmix.ai.mcpdocs.SettingChecks.requirePositive;

/**
 * Request limits, token budgets and query limits ({@code rate-limit.*}). The defaults are the production values; tests
 * override them in {@code application-test.properties}. Every value must be positive, which is checked at startup.
 */
@Component
@ConfigurationProperties(prefix = "rate-limit")
public class RateLimitProperties {

    /** Requests per client IP: 300 an hour, all of which may come in one burst. */
    private final RequestRate ip = new RequestRate("rate-limit.ip", 300, Duration.ofHours(1));
    /** Requests of all clients together: 800 a minute. */
    private final RequestRate global = new RequestRate("rate-limit.global", 800, Duration.ofMinutes(1));
    private final Tokens tokens = new Tokens();
    private final Input input = new Input();
    private final Cache cache = new Cache();

    public RequestRate getIp() {
        return ip;
    }

    public RequestRate getGlobal() {
        return global;
    }

    public Tokens getTokens() {
        return tokens;
    }

    public Input getInput() {
        return input;
    }

    public Cache getCache() {
        return cache;
    }

    /** Up to {@code capacity} requests; all of them come back at once every {@code refill-duration}. */
    public static class RequestRate {
        private final String prefix;
        private int capacity;
        private Duration refillDuration;

        private RequestRate(String prefix, int capacity, Duration refillDuration) {
            this.prefix = prefix;
            this.capacity = capacity;
            this.refillDuration = refillDuration;
        }

        public int getCapacity() {
            return capacity;
        }

        public void setCapacity(int capacity) {
            this.capacity = requirePositive(capacity, prefix + ".capacity");
        }

        public Duration getRefillDuration() {
            return refillDuration;
        }

        public void setRefillDuration(Duration refillDuration) {
            this.refillDuration = requirePositive(refillDuration, prefix + ".refill-duration");
        }
    }

    /** Estimated query tokens per minute, hour and day; each window refills gradually over its length. */
    public static class TokenWindows {
        private final String prefix;
        private int perMinute;
        private int perHour;
        private int perDay;

        private TokenWindows(String prefix, int perMinute, int perHour, int perDay) {
            this.prefix = prefix;
            this.perMinute = perMinute;
            this.perHour = perHour;
            this.perDay = perDay;
        }

        public int getPerMinute() {
            return perMinute;
        }

        public void setPerMinute(int perMinute) {
            this.perMinute = requirePositive(perMinute, prefix + ".per-minute");
        }

        public int getPerHour() {
            return perHour;
        }

        public void setPerHour(int perHour) {
            this.perHour = requirePositive(perHour, prefix + ".per-hour");
        }

        public int getPerDay() {
            return perDay;
        }

        public void setPerDay(int perDay) {
            this.perDay = requirePositive(perDay, prefix + ".per-day");
        }
    }

    /** Token budgets per client IP and of all clients together. */
    public static class Tokens {
        private final TokenWindows ip = new TokenWindows("rate-limit.tokens.ip", 20_000, 100_000, 500_000);
        private final TokenWindows global = new TokenWindows("rate-limit.tokens.global", 40_000, 400_000, 4_000_000);

        public TokenWindows getIp() {
            return ip;
        }

        public TokenWindows getGlobal() {
            return global;
        }
    }

    /** The largest query accepted. */
    public static class Input {
        private int maxQueryLength = 10_000;
        private int maxEstimatedInputTokens = 2_000;

        public int getMaxQueryLength() {
            return maxQueryLength;
        }

        public void setMaxQueryLength(int maxQueryLength) {
            this.maxQueryLength = requirePositive(maxQueryLength, "rate-limit.input.max-query-length");
        }

        public int getMaxEstimatedInputTokens() {
            return maxEstimatedInputTokens;
        }

        public void setMaxEstimatedInputTokens(int maxEstimatedInputTokens) {
            this.maxEstimatedInputTokens = requirePositive(maxEstimatedInputTokens,
                    "rate-limit.input.max-estimated-input-tokens");
        }
    }

    /**
     * The client IPs whose limits are kept in memory. A client unseen for {@code expire-duration} is forgotten and
     * starts again with full limits, its daily token budget included; at most {@code max-size} clients are kept.
     */
    public static class Cache {
        private int maxSize = 10_000;
        private Duration expireDuration = Duration.ofHours(1);

        public int getMaxSize() {
            return maxSize;
        }

        public void setMaxSize(int maxSize) {
            this.maxSize = requirePositive(maxSize, "rate-limit.cache.max-size");
        }

        public Duration getExpireDuration() {
            return expireDuration;
        }

        public void setExpireDuration(Duration expireDuration) {
            this.expireDuration = requirePositive(expireDuration, "rate-limit.cache.expire-duration");
        }
    }
}
