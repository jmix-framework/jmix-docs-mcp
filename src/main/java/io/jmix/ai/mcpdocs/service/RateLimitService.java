package io.jmix.ai.mcpdocs.service;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.jmix.ai.mcpdocs.config.RateLimitProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Optional;

/**
 * Request rate limits: one request per tool call, per client IP and for all clients together (see
 * {@link TwoLevelLimiter}). Limits and their defaults: {@link RateLimitProperties}.
 */
@Service
public class RateLimitService {

    private static final Logger logger = LoggerFactory.getLogger(RateLimitService.class);

    private final RateLimitProperties properties;
    private final TwoLevelLimiter limiter;

    public RateLimitService(RateLimitProperties properties) {
        this.properties = properties;
        RateLimitProperties.IpLimit ip = properties.getIp();
        RateLimitProperties.GlobalLimit global = properties.getGlobal();
        this.limiter = new TwoLevelLimiter(
                () -> bucket(ip.getCapacity(), ip.getRefillTokens(), ip.getRefillDuration()),
                bucket(global.getCapacity(), global.getRefillTokens(), global.getRefillDuration()),
                properties.getCache());
        logger.info("Request limits: {} per {} per IP, {} per {} in all",
                ip.getCapacity(), ip.getRefillDuration(), global.getCapacity(), global.getRefillDuration());
    }

    /** Charges one request to the client and to the shared limit, or to neither. */
    public Optional<TwoLevelLimiter.Rejection> tryConsume(String ip) {
        return limiter.tryConsume(ip, 1);
    }

    /** Charges one request to the shared limit only. */
    public boolean tryConsumeGlobal() {
        return limiter.globalBucket().tryConsume(1);
    }

    /** Charges one request to the client's limit only. */
    public boolean tryConsumeForIp(String ip) {
        return limiter.ipBucket(ip).tryConsume(1);
    }

    /** Requests the client has left; the full capacity for a client not seen recently. */
    public long getRemainingRequestsForIp(String ip) {
        Bucket bucket = limiter.ipBucketIfPresent(ip);
        return bucket != null ? bucket.getAvailableTokens() : properties.getIp().getCapacity();
    }

    public long getGlobalRemainingRequests() {
        return limiter.globalBucket().getAvailableTokens();
    }

    /** {@code refillTokens} are added at once every {@code refillDuration}, up to {@code capacity}. */
    private static Bucket bucket(int capacity, int refillTokens, Duration refillDuration) {
        return Bucket.builder()
                .addLimit(Bandwidth.builder()
                        .capacity(capacity)
                        .refillIntervally(refillTokens, refillDuration)
                        .build())
                .build();
    }
}
