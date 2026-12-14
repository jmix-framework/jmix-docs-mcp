package io.jmix.ai.mcpdocs.admission;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.BucketState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Optional;

/**
 * Budgets of estimated query tokens (see {@link TokenEstimator}), per client IP and for all clients together, each
 * over three windows: a minute against bursts, an hour and a day against sustained use.
 * <p>
 * Each budget is one Bucket4j bucket with three limits, so a query is charged against all windows atomically:
 * either every window has room and all are charged, or none is.
 */
@Service
public class TokenBudgets {

    private static final Logger logger = LoggerFactory.getLogger(TokenBudgets.class);

    /** Window order inside every bucket: index 0, 1, 2 for {@link BucketState#getCurrentSize(int)}. */
    private static final int MINUTE = 0;
    private static final int HOUR = 1;
    private static final int DAY = 2;

    private final RateLimitProperties.TokenLimit.IpTokenLimit clientBudget;
    private final TwoLevelLimiter limiter;

    public TokenBudgets(RateLimitProperties properties) {
        this.clientBudget = properties.getTokens().getIp();
        RateLimitProperties.TokenLimit.GlobalTokenLimit global = properties.getTokens().getGlobal();
        this.limiter = new TwoLevelLimiter(
                () -> bucket(clientBudget.getPerMinute(), clientBudget.getPerHour(), clientBudget.getPerDay()),
                bucket(global.getPerMinute(), global.getPerHour(), global.getPerDay()),
                properties.getCache().getMaxSize(), properties.getCache().getExpireDuration());
        logger.info("Token budgets: {}/min, {}/hour, {}/day per IP; {}/min, {}/hour, {}/day in all",
                clientBudget.getPerMinute(), clientBudget.getPerHour(), clientBudget.getPerDay(),
                global.getPerMinute(), global.getPerHour(), global.getPerDay());
    }

    /** Charges the tokens to the client's budget and to the shared one, or to neither. */
    public Optional<LimitRejection> tryConsume(String ip, int tokens) {
        return limiter.tryConsume(ip, tokens);
    }

    /** What the client has left; the full budget for a client not seen recently. */
    public TokenQuota remainingForClient(String ip) {
        return limiter.clientState(ip)
                .map(TokenBudgets::quota)
                .orElseGet(() -> new TokenQuota(
                        clientBudget.getPerMinute(), clientBudget.getPerHour(), clientBudget.getPerDay()));
    }

    public TokenQuota remainingShared() {
        return quota(limiter.sharedState());
    }

    private static TokenQuota quota(BucketState state) {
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
}
