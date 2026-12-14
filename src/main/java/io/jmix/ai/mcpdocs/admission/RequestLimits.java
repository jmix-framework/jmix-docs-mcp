package io.jmix.ai.mcpdocs.admission;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Optional;

/** Request limits: one request per tool call, per client IP and for all clients together. */
@Service
public class RequestLimits {

    private static final Logger logger = LoggerFactory.getLogger(RequestLimits.class);

    private final TwoLevelLimiter limiter;

    public RequestLimits(RateLimitProperties properties) {
        RateLimitProperties.RequestRate ip = properties.getIp();
        RateLimitProperties.RequestRate global = properties.getGlobal();
        this.limiter = new TwoLevelLimiter(
                () -> bucket(ip),
                bucket(global),
                properties.getCache().getMaxSize(), properties.getCache().getExpireDuration());
        logger.info("Request limits: {} per {} per IP, {} per {} in all",
                ip.getCapacity(), ip.getRefillDuration(), global.getCapacity(), global.getRefillDuration());
    }

    /** Charges one request to the client and to the shared limit, or to neither. */
    public Optional<LimitRejection> tryConsume(String ip) {
        return limiter.tryConsume(ip, 1);
    }

    /** All {@code capacity} requests come back at once every {@code refillDuration}. */
    private static Bucket bucket(RateLimitProperties.RequestRate rate) {
        return Bucket.builder()
                .addLimit(Bandwidth.builder()
                        .capacity(rate.getCapacity())
                        .refillIntervally(rate.getCapacity(), rate.getRefillDuration())
                        .build())
                .build();
    }
}
