package io.jmix.ai.mcpdocs.admission;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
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

    /** Values of the {@code reason} tag of {@code mcp.tool.refusals}. */
    private static final List<String> REASONS = List.of("client_request_limit", "global_request_limit",
            "invalid_query", "client_token_budget", "global_token_budget");

    private final RequestLimits requestLimits;
    private final TokenBudgets tokenBudgets;
    private final RateLimitProperties.Input input;
    private final MeterRegistry meterRegistry;

    public SearchAdmission(RequestLimits requestLimits, TokenBudgets tokenBudgets, RateLimitProperties properties,
                           MeterRegistry meterRegistry) {
        this.requestLimits = requestLimits;
        this.tokenBudgets = tokenBudgets;
        this.input = properties.getInput();
        this.meterRegistry = meterRegistry;
        // every series exists from the start, so rate() and increase() see the first refusal
        REASONS.forEach(this::refusals);
    }

    /** @return the message for the client if the search is refused, empty if it may run */
    public Optional<String> admit(String ip, String query) {
        Optional<LimitRejection> overRequestLimit = requestLimits.tryConsume(ip);
        if (overRequestLimit.isPresent()) {
            LimitRejection rejection = overRequestLimit.get();
            return refuse(ip, rejection.perClient() ? "client_request_limit" : "global_request_limit",
                    "Rate limit exceeded (" + (rejection.perClient() ? "per-client" : "global")
                    + " limit). Retry after " + roundUpToSeconds(rejection.retryAfter()) + "s");
        }

        if (query == null || query.isBlank()) {
            return refuse(ip, "invalid_query", "Validation error: Query text cannot be null or blank");
        }
        if (query.length() > input.getMaxQueryLength()) {
            return refuse(ip, "invalid_query", "Validation error: Query text exceeds maximum length of " + input.getMaxQueryLength()
                    + " characters (got " + query.length() + ")");
        }
        int tokens = estimateTokens(query);
        if (tokens > input.getMaxEstimatedInputTokens()) {
            return refuse(ip, "invalid_query", "Validation error: Estimated input tokens (" + tokens + ") exceeds maximum of "
                    + input.getMaxEstimatedInputTokens());
        }

        Optional<LimitRejection> overBudget = tokenBudgets.tryConsume(ip, tokens);
        if (overBudget.isPresent()) {
            boolean perClient = overBudget.get().perClient();
            return refuse(ip, perClient ? "client_token_budget" : "global_token_budget", perClient
                    ? "Token budget exceeded for IP " + ip + ". Remaining: " + tokenBudgets.remainingForClient(ip)
                    : "Global token budget exceeded. Remaining: " + tokenBudgets.remainingShared());
        }

        logger.debug("Admitted a search from {}: {} tokens", ip, tokens);
        return Optional.empty();
    }

    private Optional<String> refuse(String ip, String reason, String message) {
        refusals(reason).increment();
        logger.warn("Refused a search from {}: {}", ip, message);
        return Optional.of(message);
    }

    private Counter refusals(String reason) {
        return Counter.builder("mcp.tool.refusals")
                .description("Tool calls refused before the search: limits, budgets or an invalid query")
                .tag("reason", reason)
                .register(meterRegistry);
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
