package io.jmix.ai.mcpdocs.admission;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Optional;

/**
 * Decides whether a search may run, and charges it to the limits when it may:
 * <ol>
 *   <li>one request against the request limits, so that invalid requests cannot be sent without limit either;</li>
 *   <li>the query: not blank, not too long, not too many estimated tokens;</li>
 *   <li>the estimated tokens against the token budgets.</li>
 * </ol>
 * Search options are not checked here: the backend owns that contract.
 */
@Service
public class SearchAdmission {

    private static final Logger logger = LoggerFactory.getLogger(SearchAdmission.class);

    private final RequestLimits requestLimits;
    private final TokenBudgets tokenBudgets;
    private final RateLimitProperties.Input input;

    public SearchAdmission(RequestLimits requestLimits, TokenBudgets tokenBudgets, RateLimitProperties properties) {
        this.requestLimits = requestLimits;
        this.tokenBudgets = tokenBudgets;
        this.input = properties.getInput();
    }

    /** @return the message for the client if the search is refused, empty if it may run */
    public Optional<String> admit(String ip, String query) {
        Optional<LimitRejection> overRequestLimit = requestLimits.tryConsume(ip);
        if (overRequestLimit.isPresent()) {
            LimitRejection rejection = overRequestLimit.get();
            return refuse(ip, "Rate limit exceeded (" + (rejection.perClient() ? "per-client" : "global")
                    + " limit). Retry after " + roundUpToSeconds(rejection.retryAfter()) + "s");
        }

        if (query == null || query.isBlank()) {
            return refuse(ip, "Validation error: Query text cannot be null or blank");
        }
        if (query.length() > input.getMaxQueryLength()) {
            return refuse(ip, "Validation error: Query text exceeds maximum length of " + input.getMaxQueryLength()
                    + " characters (got " + query.length() + ")");
        }
        int tokens = estimateTokens(query);
        if (tokens > input.getMaxEstimatedInputTokens()) {
            return refuse(ip, "Validation error: Estimated input tokens (" + tokens + ") exceeds maximum of "
                    + input.getMaxEstimatedInputTokens());
        }

        Optional<LimitRejection> overBudget = tokenBudgets.tryConsume(ip, tokens);
        if (overBudget.isPresent()) {
            return refuse(ip, overBudget.get().perClient()
                    ? "Token budget exceeded for IP " + ip + ". Remaining: " + tokenBudgets.remainingForClient(ip)
                    : "Global token budget exceeded. Remaining: " + tokenBudgets.remainingShared());
        }

        logger.debug("Admitted a search from {}: {} tokens", ip, tokens);
        return Optional.empty();
    }

    private static Optional<String> refuse(String ip, String message) {
        logger.warn("Refused a search from {}: {}", ip, message);
        return Optional.of(message);
    }

    /** At least a second: "retry after 0s" would invite an immediate retry that fails again. */
    private static long roundUpToSeconds(Duration wait) {
        return Math.max(1, (wait.toNanos() + 999_999_999L) / 1_000_000_000L);
    }

    /** About 4 characters per token for English text. */
    private static int estimateTokens(String text) {
        return (int) Math.ceil(text.length() / 4.0);
    }
}
