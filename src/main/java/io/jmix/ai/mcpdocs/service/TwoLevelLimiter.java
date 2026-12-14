package io.jmix.ai.mcpdocs.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import io.jmix.ai.mcpdocs.config.RateLimitProperties;

import java.time.Duration;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * A limit per client IP plus one shared by all clients, charged together.
 * <p>
 * The client's own limit is charged first: a client over its limit must not use up the limit shared by everyone. If
 * the shared limit then rejects, the client's charge is given back, so a client does not lose its quota because the
 * server as a whole is busy. Under concurrent requests of the same IP at its limit the refund can be off by the
 * amount; that is accepted for an abuse limit.
 */
public final class TwoLevelLimiter {

    /** Which limit rejected. */
    public enum Scope { IP, GLOBAL }

    /**
     * @param retryAfter how long until the rejecting limit has room for the same amount again
     */
    public record Rejection(Scope scope, Duration retryAfter) {
    }

    private final Cache<String, Bucket> ipBuckets;
    private final Supplier<Bucket> newIpBucket;
    private final Bucket globalBucket;

    TwoLevelLimiter(Supplier<Bucket> newIpBucket, Bucket globalBucket, RateLimitProperties.Cache cache) {
        this.newIpBucket = newIpBucket;
        this.globalBucket = globalBucket;
        this.ipBuckets = Caffeine.newBuilder()
                .maximumSize(cache.getMaxSize())
                .expireAfterAccess(cache.getExpireDuration())
                .build();
    }

    /** Charges {@code amount} to the client's limit and the shared one, or to neither. */
    public Optional<Rejection> tryConsume(String ip, long amount) {
        Bucket ipBucket = ipBucket(ip);
        ConsumptionProbe ipProbe = ipBucket.tryConsumeAndReturnRemaining(amount);
        if (!ipProbe.isConsumed()) {
            return Optional.of(new Rejection(Scope.IP, Duration.ofNanos(ipProbe.getNanosToWaitForRefill())));
        }
        ConsumptionProbe globalProbe = globalBucket.tryConsumeAndReturnRemaining(amount);
        if (!globalProbe.isConsumed()) {
            // the same bucket object that was charged, even if the cache has replaced it since
            ipBucket.addTokens(amount);
            return Optional.of(new Rejection(Scope.GLOBAL, Duration.ofNanos(globalProbe.getNanosToWaitForRefill())));
        }
        return Optional.empty();
    }

    Bucket ipBucket(String ip) {
        return ipBuckets.get(ip, key -> newIpBucket.get());
    }

    /** The client's bucket if the client has been seen and not evicted since. */
    Bucket ipBucketIfPresent(String ip) {
        return ipBuckets.getIfPresent(ip);
    }

    Bucket globalBucket() {
        return globalBucket;
    }
}
