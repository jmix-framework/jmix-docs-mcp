package io.jmix.ai.mcpdocs.admission;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.BucketState;
import io.github.bucket4j.ConsumptionProbe;

import java.time.Duration;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * A limit per client IP plus one shared by all clients, charged together.
 * <p>
 * The client's own limit is charged first: a client over its limit must not use up the limit shared by everyone. If
 * the shared limit then refuses, the client's charge is given back, so a client does not lose its quota because the
 * server as a whole is busy. Under concurrent requests of the same IP at its limit the refund can be off by the
 * amount; that is accepted for an abuse limit.
 * <p>
 * A client's bucket is forgotten after {@code idleExpiry} without requests, and the client then starts with a full
 * one again.
 */
public class TwoLevelLimiter {

    private final Cache<String, Bucket> ipBuckets;
    private final Supplier<Bucket> newIpBucket;
    private final Bucket globalBucket;

    public TwoLevelLimiter(Supplier<Bucket> newIpBucket, Bucket globalBucket, long maxClients, Duration idleExpiry) {
        this.newIpBucket = newIpBucket;
        this.globalBucket = globalBucket;
        this.ipBuckets = Caffeine.newBuilder()
                .maximumSize(maxClients)
                .expireAfterAccess(idleExpiry)
                .build();
    }

    /** Charges {@code amount} to the client's limit and the shared one, or to neither. */
    public Optional<LimitRejection> tryConsume(String ip, long amount) {
        Bucket ipBucket = ipBuckets.get(ip, key -> newIpBucket.get());
        ConsumptionProbe ipProbe = ipBucket.tryConsumeAndReturnRemaining(amount);
        if (!ipProbe.isConsumed()) {
            return Optional.of(new LimitRejection(true, Duration.ofNanos(ipProbe.getNanosToWaitForRefill())));
        }
        ConsumptionProbe globalProbe = globalBucket.tryConsumeAndReturnRemaining(amount);
        if (!globalProbe.isConsumed()) {
            // the same bucket object that was charged, even if the cache has replaced it since
            ipBucket.addTokens(amount);
            return Optional.of(new LimitRejection(false, Duration.ofNanos(globalProbe.getNanosToWaitForRefill())));
        }
        return Optional.empty();
    }

    /** What the client has left, or empty if the client has not been seen since its bucket was forgotten. */
    public Optional<BucketState> clientState(String ip) {
        return Optional.ofNullable(ipBuckets.getIfPresent(ip)).map(TwoLevelLimiter::state);
    }

    public BucketState sharedState() {
        return state(globalBucket);
    }

    private static BucketState state(Bucket bucket) {
        // the verbose call refills the limits first, so the state is current; it is a copy
        return bucket.asVerbose().getAvailableTokens().getState();
    }
}
