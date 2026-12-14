package io.jmix.ai.mcpdocs.service;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.modelcontextprotocol.spec.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static org.apache.commons.lang3.StringUtils.abbreviate;
import static org.apache.commons.lang3.exception.ExceptionUtils.getRootCauseMessage;

/**
 * Runs a tool call, logs it in one line and records it in the {@code mcp.tool.calls} timer, tagged with the tool and
 * the outcome. Failures become tool results with {@code isError: true}; only messages written for the client are
 * passed on, so internal details such as the backend URL stay in the log.
 */
@Component
public class McpToolTelemetry {

    static final String TOOL_CALLS_METRIC = "mcp.tool.calls";
    static final String UNAVAILABLE_MESSAGE = "The Jmix docs backend is unavailable or did not answer in time. Try again later.";
    static final String INTERNAL_ERROR_MESSAGE = "Internal error.";

    private final JsonMapper jsonMapper;
    private final MeterRegistry meterRegistry;
    private final Set<String> registeredTools = ConcurrentHashMap.newKeySet();

    public McpToolTelemetry(JsonMapper jsonMapper, MeterRegistry meterRegistry) {
        this.jsonMapper = jsonMapper;
        this.meterRegistry = meterRegistry;
    }

    public McpSchema.CallToolResult executeWithTelemetry(ToolExecutionContext context, Supplier<String> operation) {
        Logger logger = LoggerFactory.getLogger(context.toolClass);
        String params = formatParams(context.params);
        Timer.Sample sample = Timer.start(meterRegistry);

        McpSchema.CallToolResult result;
        Outcome outcome;
        RuntimeException failure = null;
        try {
            String text = Objects.requireNonNull(operation.get(), "tool returned no result");
            result = McpSchema.CallToolResult.builder().addTextContent(text).build();
            outcome = Outcome.SUCCESS;
        } catch (RuntimeException e) {
            failure = e;
            outcome = Outcome.of(e);
            result = McpSchema.CallToolResult.builder()
                    .addTextContent("Error: " + outcome.clientMessage(e))
                    .isError(true)
                    .build();
        } catch (Error e) {
            long millis = record(sample, context, Outcome.ERROR);
            logger.error(">>> [ERROR] Tool: {}, Params: {}, Failed after {} ms", context.toolName, params, millis, e);
            throw e;
        }

        long millis = record(sample, context, outcome);
        switch (outcome) {
            case SUCCESS -> logger.info(">>> [SUCCESS] Tool: {}, Params: {}, Duration: {} ms",
                    context.toolName, params, millis);
            case BACKEND_REJECTED -> logger.warn(">>> [REJECTED] Tool: {}, Params: {}, Duration: {} ms: {}",
                    context.toolName, params, millis, failure.getMessage());
            case ERROR -> logger.error(">>> [ERROR] Tool: {}, Params: {}, Failed after {} ms",
                    context.toolName, params, millis, failure);
            default -> logger.error(">>> [ERROR] Tool: {}, Params: {}, Failed after {} ms ({}): {}{}",
                    context.toolName, params, millis, outcome.tag, getRootCauseMessage(failure),
                    failure instanceof BackendRequestException backend && backend.getBackendDetail() != null
                            ? ", backend sent: " + backend.getBackendDetail() : "");
        }
        return result;
    }

    private long record(Timer.Sample sample, ToolExecutionContext context, Outcome outcome) {
        if (registeredTools.add(context.toolName)) {
            // Every outcome series exists from the first call on, so rate() and increase() see the first failure
            for (Outcome each : Outcome.values()) {
                timer(context.toolName, each);
            }
        }
        return TimeUnit.NANOSECONDS.toMillis(sample.stop(timer(context.toolName, outcome)));
    }

    private Timer timer(String tool, Outcome outcome) {
        return Timer.builder(TOOL_CALLS_METRIC)
                .description("MCP tool calls by outcome")
                .tag("tool", tool)
                .tag("outcome", outcome.tag)
                .register(meterRegistry);
    }

    /** Outcome of a tool call, the {@code outcome} tag of {@link #TOOL_CALLS_METRIC}. */
    enum Outcome {
        SUCCESS("success"),
        /** The backend refused the request because of its input (400, 422). */
        BACKEND_REJECTED("backend_rejected"),
        /** The backend answered with another error, a redirect, or a body that is not a search result. */
        BACKEND_ERROR("backend_error"),
        /** The backend could not be reached or did not answer: connection refused, unknown host, timeout. */
        BACKEND_UNREACHABLE("backend_unreachable"),
        /** A failure in this server. */
        ERROR("error");

        final String tag;

        Outcome(String tag) {
            this.tag = tag;
        }

        static Outcome of(RuntimeException e) {
            if (e instanceof BackendRequestException backend) {
                return backend.isRejection() ? BACKEND_REJECTED : BACKEND_ERROR;
            }
            if (e instanceof ResourceAccessException || (e instanceof RestClientException && hasIoCause(e))) {
                // RestClient reports a read timeout or a reset while reading the status as a plain
                // RestClientException caused by an (Unchecked)IOException
                return BACKEND_UNREACHABLE;
            }
            if (e instanceof RestClientException) {
                return BACKEND_ERROR;
            }
            return ERROR;
        }

        private static boolean hasIoCause(Throwable e) {
            for (Throwable cause = e.getCause(); cause != null; cause = cause.getCause()) {
                if (cause instanceof IOException || cause instanceof UncheckedIOException) {
                    return true;
                }
            }
            return false;
        }

        /** Text for the client's LLM: actionable for its own mistakes, generic otherwise. */
        String clientMessage(RuntimeException e) {
            return switch (this) {
                case BACKEND_REJECTED -> e.getMessage();
                case BACKEND_ERROR -> e instanceof BackendRequestException
                        ? e.getMessage() : JmixContentSearchService.INVALID_RESPONSE_MESSAGE;
                case BACKEND_UNREACHABLE -> UNAVAILABLE_MESSAGE;
                default -> INTERNAL_ERROR_MESSAGE;
            };
        }
    }

    private String formatParams(Map<?, ?> params) {
        if (params == null || params.isEmpty()) {
            return "{}";
        }

        Map<Object, String> abbreviatedParams = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : params.entrySet()) {
            String key = String.valueOf(entry.getKey());
            String value = abbreviateValue(entry.getValue());
            abbreviatedParams.put(key, value);
        }

        try {
            String json = jsonMapper.writeValueAsString(abbreviatedParams);
            return abbreviate(json, 200);
        } catch (JacksonException e) {
            return formatAsSimpleString(abbreviatedParams);
        }
    }

    private String abbreviateValue(Object value) {
        if (value == null) {
            return "null";
        }

        String stringValue = value.toString();

        if (value instanceof java.util.Collection<?> collection) {
            return String.format("[%d items]", collection.size());
        }
        if (value.getClass().isArray()) {
            if (value instanceof Object[] array) {
                return String.format("[%d items]", array.length);
            }
            return "[array]";
        }

        if (stringValue.length() > 50) {
            return abbreviate(stringValue, 50);
        }

        return stringValue;
    }

    private String formatAsSimpleString(Map<Object, String> params) {
        String formatted = params.entrySet().stream()
                .map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining(", ", "{", "}"));

        return abbreviate(formatted, 200);
    }

    public static class ToolExecutionContext {
        private final Class<?> toolClass;
        private final String toolName;
        private final Map<?, ?> params;

        private ToolExecutionContext(Builder builder) {
            this.toolClass = builder.toolClass;
            this.toolName = builder.toolName;
            this.params = builder.params;
        }

        public static Builder builder() {
            return new Builder();
        }

        public static class Builder {
            private Class<?> toolClass;
            private String toolName;
            private Map<?, ?> params;

            public Builder toolClass(Class<?> toolClass) {
                this.toolClass = toolClass;
                return this;
            }

            public Builder toolName(String toolName) {
                this.toolName = toolName;
                return this;
            }

            public Builder params(Map<?, ?> params) {
                this.params = params;
                return this;
            }

            public Builder paramToLog(String key, Object value) {
                if (this.params == null) {
                    this.params = new LinkedHashMap<>();
                }
                ((Map<Object, Object>) this.params).put(key, value);
                return this;
            }

            public ToolExecutionContext build() {
                if (toolClass == null) {
                    throw new IllegalStateException("toolClass is required");
                }
                if (toolName == null) {
                    throw new IllegalStateException("toolName is required");
                }
                return new ToolExecutionContext(this);
            }
        }
    }
}