package io.jmix.ai.mcpdocs.admission;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Optional;

/** Request limits: one request per tool call, per client IP and for all clients together. */
@Service
public class RequestLimits {

    private static final Logger logger = LoggerFactory.getLogger(RequestLimits.class);

    private final TwoLevelLimiter limiter;

    public RequestLimits(RateLimitProperties properties) {
        RateLimitProperties.IpLimit ip = properties.getIp();
        RateLimitProperties.GlobalLimit global = properties.getGlobal();
        this.limiter = new TwoLevelLimiter(
                () -> bucket(ip.getCapacity(), ip.getRefillTokens(), ip.getRefillDuration()),
                bucket(global.getCapacity(), global.getRefillTokens(), global.getRefillDuration()),
                properties.getCache().getMaxSize(), properties.getCache().getExpireDuration());
        logger.info("Request limits: {} per {} per IP, {} per {} in all",
                ip.getCapacity(), ip.getRefillDuration(), global.getCapacity(), global.getRefillDuration());
    }

    /** Charges one request to the client and to the shared limit, or to neither. */
    public Optional<LimitRejection> tryConsume(String ip) {
        return limiter.tryConsume(ip, 1);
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
