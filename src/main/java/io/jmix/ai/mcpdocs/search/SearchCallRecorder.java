package io.jmix.ai.mcpdocs.search;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

import static org.apache.commons.lang3.StringUtils.abbreviate;
import static org.apache.commons.lang3.exception.ExceptionUtils.getRootCauseMessage;

/**
 * Records each admitted search: one sample of the {@code mcp.tool.calls} timer, tagged with the tool and the
 * {@link SearchOutcome}, and one log line. The query text is not logged.
 */
@Component
public class SearchCallRecorder {

    private static final Logger logger = LoggerFactory.getLogger(SearchCallRecorder.class);

    private final MeterRegistry meterRegistry;

    public SearchCallRecorder(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        // Every outcome series exists from the start, so rate() and increase() see the first failure
        for (SearchOutcome outcome : SearchOutcome.values()) {
            timer(outcome);
        }
    }

    public Timer.Sample start() {
        return Timer.start(meterRegistry);
    }

    public void record(Timer.Sample sample, SearchOutcome outcome, SearchOptions options, @Nullable Throwable failure) {
        long millis = TimeUnit.NANOSECONDS.toMillis(sample.stop(timer(outcome)));
        String params = abbreviate(String.valueOf(options), 200);
        switch (outcome) {
            case SUCCESS -> logger.info("Search succeeded in {} ms: {}", millis, params);
            case BACKEND_REJECTED -> logger.warn("Search rejected by the backend in {} ms: {}: {}",
                    millis, params, failure != null ? failure.getMessage() : "");
            case ERROR -> logger.error("Search failed in {} ms: {}", millis, params, failure);
            default -> logger.error("Search failed in {} ms ({}): {}: {}{}", millis, outcome.tag(), params,
                    failure != null ? getRootCauseMessage(failure) : "",
                    failure instanceof BackendFailure backend && backend.backendDetail() != null
                            ? ", backend sent: " + backend.backendDetail() : "");
        }
    }

    private Timer timer(SearchOutcome outcome) {
        return Timer.builder("mcp.tool.calls")
                .description("MCP tool calls by outcome")
                .tag("tool", JmixDocsTool.NAME)
                .tag("outcome", outcome.tag())
                .register(meterRegistry);
    }
}
