package io.jmix.ai.mcpdocs.service;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.BucketState;
import io.jmix.ai.mcpdocs.config.RateLimitProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Optional;

/**
 * Budgets of estimated query tokens (see {@link TokenEstimator}), per client IP and for all clients together (see
 * {@link TwoLevelLimiter}), each over three windows: a minute against bursts, an hour and a day against sustained
 * use.
 * <p>
 * Each budget is one Bucket4j bucket with three limits, so a query is charged against all windows atomically:
 * either every window has room and all are charged, or none is.
 */
@Service
public class TokenBudgetService {

    private static final Logger logger = LoggerFactory.getLogger(TokenBudgetService.class);

    /** Window order inside every bucket: index 0, 1, 2 for {@link BucketState#getCurrentSize(int)}. */
    private static final int MINUTE = 0;
    private static final int HOUR = 1;
    private static final int DAY = 2;

    private final RateLimitProperties properties;
    private final TwoLevelLimiter limiter;

    public TokenBudgetService(RateLimitProperties properties) {
        this.properties = properties;
        RateLimitProperties.TokenLimit.IpTokenLimit ip = properties.getTokens().getIp();
        RateLimitProperties.TokenLimit.GlobalTokenLimit global = properties.getTokens().getGlobal();
        this.limiter = new TwoLevelLimiter(
                () -> bucket(ip.getPerMinute(), ip.getPerHour(), ip.getPerDay()),
                bucket(global.getPerMinute(), global.getPerHour(), global.getPerDay()),
                properties.getCache());
        logger.info("Token budgets: {}/min, {}/hour, {}/day per IP; {}/min, {}/hour, {}/day in all",
                ip.getPerMinute(), ip.getPerHour(), ip.getPerDay(),
                global.getPerMinute(), global.getPerHour(), global.getPerDay());
    }

    /** Charges the tokens to the client's budget and to the shared one, or to neither. */
    public Optional<TwoLevelLimiter.Rejection> tryConsume(String ip, int tokens) {
        return limiter.tryConsume(ip, tokens);
    }

    /** Charges the tokens to the shared budget only. */
    public boolean tryConsumeGlobal(int tokens) {
        return limiter.globalBucket().tryConsume(tokens);
    }

    /** Charges the tokens to the client's budget only. */
    public boolean tryConsumeForIp(String ip, int tokens) {
        return limiter.ipBucket(ip).tryConsume(tokens);
    }

    /** What the client has left; the full budget for a client not seen recently. */
    public TokenQuota getRemainingTokensForIp(String ip) {
        Bucket bucket = limiter.ipBucketIfPresent(ip);
        if (bucket == null) {
            RateLimitProperties.TokenLimit.IpTokenLimit limit = properties.getTokens().getIp();
            return new TokenQuota(limit.getPerMinute(), limit.getPerHour(), limit.getPerDay());
        }
        return remaining(bucket);
    }

    public TokenQuota getGlobalRemainingTokens() {
        return remaining(limiter.globalBucket());
    }

    private static TokenQuota remaining(Bucket bucket) {
        // The verbose call refills the windows first, so the state is current
        BucketState state = bucket.asVerbose().getAvailableTokens().getState();
        return new TokenQuota(state.getCurrentSize(MINUTE), state.getCurrentSize(HOUR), state.getCurrentSize(DAY));
    }

    private static Bucket bucket(int perMinute, int perHour, int perDay) {
        return Bucket.builder()
                .addLimit(window(perMinute, Duration.ofMinutes(1)))
                .addLimit(window(perHour, Duration.ofHours(1)))
                .addLimit(window(perDay, Duration.ofDays(1)))
                .build();
    }

    private static Bandwidth window(int capacity, Duration period) {
        return Bandwidth.builder()
                .capacity(capacity)
                .refillGreedy(capacity, period)
                .build();
    }

    /** Remaining tokens in each window. */
    public record TokenQuota(long perMinute, long perHour, long perDay) {

        @Override
        public String toString() {
            return String.format("%d/min, %d/hour, %d/day", perMinute, perHour, perDay);
        }
    }
}
