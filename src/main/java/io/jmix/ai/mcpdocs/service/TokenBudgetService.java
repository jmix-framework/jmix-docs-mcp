package io.jmix.ai.mcpdocs.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.BucketState;
import io.jmix.ai.mcpdocs.config.RateLimitProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * Budgets of estimated query tokens (see {@link TokenEstimator}), per client IP and global, each over three
 * windows: a minute against bursts, an hour and a day against sustained use.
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
    private final Cache<String, Bucket> ipBuckets;
    private final Bucket globalBucket;

    public TokenBudgetService(RateLimitProperties properties) {
        this.properties = properties;
        this.ipBuckets = Caffeine.newBuilder()
                .maximumSize(properties.getCache().getMaxSize())
                .expireAfterAccess(properties.getCache().getExpireDuration())
                .build();
        RateLimitProperties.TokenLimit.GlobalTokenLimit global = properties.getTokens().getGlobal();
        this.globalBucket = createBucket(global.getPerMinute(), global.getPerHour(), global.getPerDay());

        logger.info("TokenBudgetService initialized with global limits: {}/min, {}/hour, {}/day",
                global.getPerMinute(), global.getPerHour(), global.getPerDay());
    }

    /**
     * Charges the tokens to the global budget.
     *
     * @return true if every window had room and was charged, false if nothing was charged
     */
    public boolean tryConsumeGlobal(int tokens) {
        return globalBucket.tryConsume(tokens);
    }

    /**
     * Charges the tokens to the budget of one IP address.
     *
     * @return true if every window had room and was charged, false if nothing was charged
     */
    public boolean tryConsumeForIp(String ipAddress, int tokens) {
        return ipBuckets.get(ipAddress, ip -> createIpBucket()).tryConsume(tokens);
    }

    /**
     * Gives back tokens that {@link #tryConsumeForIp} charged, when the query is rejected by the global budget
     * afterwards. Each window is refilled by the same amount, but never above its capacity. Under concurrent
     * queries of the same IP at the limit, this can be off by the refunded tokens; that is accepted for an abuse
     * limit.
     */
    public void refundForIp(String ipAddress, int tokens) {
        Bucket bucket = ipBuckets.getIfPresent(ipAddress);
        if (bucket != null) {
            bucket.addTokens(tokens);
        }
    }

    public TokenQuota getRemainingTokensForIp(String ipAddress) {
        Bucket bucket = ipBuckets.getIfPresent(ipAddress);
        if (bucket == null) {
            RateLimitProperties.TokenLimit.IpTokenLimit ip = properties.getTokens().getIp();
            return new TokenQuota(ip.getPerMinute(), ip.getPerHour(), ip.getPerDay());
        }
        return remaining(bucket);
    }

    public TokenQuota getGlobalRemainingTokens() {
        return remaining(globalBucket);
    }

    private static TokenQuota remaining(Bucket bucket) {
        // The verbose call refills the windows first, so the state is current
        BucketState state = bucket.asVerbose().getAvailableTokens().getState();
        return new TokenQuota(state.getCurrentSize(MINUTE), state.getCurrentSize(HOUR), state.getCurrentSize(DAY));
    }

    private Bucket createIpBucket() {
        RateLimitProperties.TokenLimit.IpTokenLimit ip = properties.getTokens().getIp();
        return createBucket(ip.getPerMinute(), ip.getPerHour(), ip.getPerDay());
    }

    private static Bucket createBucket(int perMinute, int perHour, int perDay) {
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

        public long getMinimum() {
            return Math.min(perMinute, Math.min(perHour, perDay));
        }

        @Override
        public String toString() {
            return String.format("%d/min, %d/hour, %d/day", perMinute, perHour, perDay);
        }
    }
}
