package io.jmix.ai.mcpdocs.validation;

import io.jmix.ai.mcpdocs.util.McpHttpHeaders;
import io.jmix.ai.mcpdocs.config.RateLimitProperties;
import io.jmix.ai.mcpdocs.service.RateLimitService;
import io.jmix.ai.mcpdocs.service.TokenBudgetService;
import io.jmix.ai.mcpdocs.service.TokenEstimator;
import io.jmix.ai.mcpdocs.service.TwoLevelLimiter;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Duration;
import java.util.Optional;

/**
 * Decides whether a tool call may run, in this order:
 * <ol>
 *   <li>the request limits, so that invalid requests cannot be sent without limit either;</li>
 *   <li>the input: not blank, not too long, not too many estimated tokens;</li>
 *   <li>the token budgets.</li>
 * </ol>
 * The limits and budgets are charged when they admit the call. Search options (jmixVersion, maxResults, tokens) are
 * not checked here: the backend owns that contract, and its rejection reaches the client as a readable error.
 */
@Service
public class McpRequestValidator {

    private static final Logger logger = LoggerFactory.getLogger(McpRequestValidator.class);

    private final RateLimitService rateLimitService;
    private final TokenBudgetService tokenBudgetService;
    private final RateLimitProperties rateLimitProperties;

    public McpRequestValidator(RateLimitService rateLimitService,
                               TokenBudgetService tokenBudgetService,
                               RateLimitProperties rateLimitProperties) {
        this.rateLimitService = rateLimitService;
        this.tokenBudgetService = tokenBudgetService;
        this.rateLimitProperties = rateLimitProperties;
    }

    /**
     * Charges the call to the limits and budgets if it may run.
     *
     * @return the message for the client if the call is rejected, empty if it may run
     */
    public Optional<String> admit(String queryText) {
        String ip = getClientIp();

        Optional<TwoLevelLimiter.Rejection> rateLimited = rateLimitService.tryConsume(ip);
        if (rateLimited.isPresent()) {
            TwoLevelLimiter.Rejection rejection = rateLimited.get();
            return reject(ip, String.format("Rate limit exceeded (%s limit). Retry after %ds",
                    rejection.scope() == TwoLevelLimiter.Scope.IP ? "per-client" : "global",
                    roundUpToSeconds(rejection.retryAfter())));
        }

        Optional<String> invalid = checkInput(queryText);
        if (invalid.isPresent()) {
            return reject(ip, invalid.get());
        }

        int tokens = TokenEstimator.estimateTokens(queryText);
        Optional<TwoLevelLimiter.Rejection> overBudget = tokenBudgetService.tryConsume(ip, tokens);
        if (overBudget.isPresent()) {
            return reject(ip, overBudget.get().scope() == TwoLevelLimiter.Scope.IP
                    ? "Token budget exceeded for IP " + ip + ". Remaining: " + tokenBudgetService.getRemainingTokensForIp(ip)
                    : "Global token budget exceeded. Remaining: " + tokenBudgetService.getGlobalRemainingTokens());
        }

        logger.debug("Admitted a call from {}: {} tokens", ip, tokens);
        return Optional.empty();
    }

    private Optional<String> checkInput(String queryText) {
        if (queryText == null || queryText.isBlank()) {
            return Optional.of("Validation error: Query text cannot be null or blank");
        }
        int maxLength = rateLimitProperties.getInput().getMaxQueryLength();
        if (queryText.length() > maxLength) {
            return Optional.of(String.format(
                    "Validation error: Query text exceeds maximum length of %d characters (got %d)",
                    maxLength, queryText.length()));
        }
        int tokens = TokenEstimator.estimateTokens(queryText);
        int maxTokens = rateLimitProperties.getInput().getMaxEstimatedInputTokens();
        if (tokens > maxTokens) {
            return Optional.of(String.format(
                    "Validation error: Estimated input tokens (%d) exceeds maximum of %d", tokens, maxTokens));
        }
        return Optional.empty();
    }

    private static Optional<String> reject(String ip, String message) {
        logger.warn("Rejected a call from {}: {}", ip, message);
        return Optional.of(message);
    }

    /** At least a second: "retry after 0s" would invite an immediate retry that fails again. */
    private static long roundUpToSeconds(Duration wait) {
        return Math.max(1, (wait.toNanos() + 999_999_999L) / 1_000_000_000L);
    }

    /**
     * Extract client IP address from current HTTP request.
     */
    private String getClientIp() {
        ServletRequestAttributes attributes = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        if (attributes == null) {
            return "unknown";
        }

        HttpServletRequest request = attributes.getRequest();
        String ip = request.getHeader(McpHttpHeaders.X_FORWARDED_FOR);

        if (ip == null || ip.isEmpty() || "unknown".equalsIgnoreCase(ip)) {
            ip = request.getHeader(McpHttpHeaders.X_REAL_IP);
        }

        if (ip == null || ip.isEmpty() || "unknown".equalsIgnoreCase(ip)) {
            ip = request.getRemoteAddr();
        }

        // Handle multiple IPs in X-Forwarded-For (take the first one)
        if (ip != null && ip.contains(",")) {
            ip = ip.split(",")[0].trim();
        }

        return ip != null ? ip : "unknown";
    }
}
