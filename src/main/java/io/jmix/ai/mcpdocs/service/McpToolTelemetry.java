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

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static org.apache.commons.lang3.StringUtils.abbreviate;

/**
 * Runs a tool call, logs it once and records it in the {@code mcp.tool.calls} timer, tagged with the tool and the
 * outcome. Failures become tool results with {@code isError: true}; only messages written for the client (backend
 * rejections) are passed on, other errors get a generic text.
 */
@Component
public class McpToolTelemetry {

    static final String TOOL_CALLS_METRIC = "mcp.tool.calls";

    private final JsonMapper jsonMapper;
    private final MeterRegistry meterRegistry;

    public McpToolTelemetry(JsonMapper jsonMapper, MeterRegistry meterRegistry) {
        this.jsonMapper = jsonMapper;
        this.meterRegistry = meterRegistry;
    }

    public McpSchema.CallToolResult executeWithTelemetry(ToolExecutionContext context, Supplier<String> operation) {
        Logger logger = LoggerFactory.getLogger(context.toolClass);
        String params = formatParams(context.params);
        logger.info(">>> [START] Tool: {}, Params: {}", context.toolName, params);

        Timer.Sample sample = Timer.start(meterRegistry);
        try {
            String result = operation.get();
            long millis = record(sample, context, Outcome.SUCCESS);
            logger.info(">>> [SUCCESS] Tool: {}, Params: {}, Duration: {} ms", context.toolName, params, millis);
            return McpSchema.CallToolResult.builder().addTextContent(result).build();
        } catch (RuntimeException e) {
            Outcome outcome = Outcome.of(e);
            long millis = record(sample, context, outcome);
            switch (outcome) {
                case BACKEND_REJECTED -> logger.warn(">>> [REJECTED] Tool: {}, Params: {}, Duration: {} ms: {}",
                        context.toolName, params, millis, e.getMessage());
                case ERROR -> logger.error(">>> [ERROR] Tool: {}, Params: {}, Failed after {} ms",
                        context.toolName, params, millis, e);
                default -> logger.error(">>> [ERROR] Tool: {}, Params: {}, Failed after {} ms ({}): {}",
                        context.toolName, params, millis, outcome.tag, e.getMessage());
            }
            return McpSchema.CallToolResult.builder()
                    .addTextContent("Error: " + outcome.clientMessage(e))
                    .isError(true)
                    .build();
        }
    }

    private long record(Timer.Sample sample, ToolExecutionContext context, Outcome outcome) {
        long nanos = sample.stop(Timer.builder(TOOL_CALLS_METRIC)
                .description("MCP tool calls by outcome")
                .tag("tool", context.toolName)
                .tag("outcome", outcome.tag)
                .register(meterRegistry));
        return TimeUnit.NANOSECONDS.toMillis(nanos);
    }

    /** Outcome of a tool call, the {@code outcome} tag of {@link #TOOL_CALLS_METRIC}. */
    enum Outcome {
        SUCCESS("success"),
        /** The backend refused the request (4xx), usually because of the client's input. */
        BACKEND_REJECTED("backend_rejected"),
        /** The backend answered with an error (5xx) or an unreadable response. */
        BACKEND_ERROR("backend_error"),
        /** The backend could not be reached: connection refused, unknown host, timeout. */
        BACKEND_UNREACHABLE("backend_unreachable"),
        ERROR("error");

        final String tag;

        Outcome(String tag) {
            this.tag = tag;
        }

        static Outcome of(RuntimeException e) {
            if (e instanceof BackendRequestException backend) {
                return backend.isRejection() ? BACKEND_REJECTED : BACKEND_ERROR;
            }
            if (e instanceof ResourceAccessException) {
                return BACKEND_UNREACHABLE;
            }
            if (e instanceof RestClientException) {
                return BACKEND_ERROR;
            }
            return ERROR;
        }

        /** Text for the client's LLM; internal details such as the backend URL stay in the log. */
        String clientMessage(RuntimeException e) {
            return switch (this) {
                case BACKEND_REJECTED, BACKEND_ERROR -> e instanceof BackendRequestException
                        ? e.getMessage() : "The Jmix docs backend returned an invalid response. Try again later.";
                case BACKEND_UNREACHABLE -> "The Jmix docs backend is unavailable. Try again later.";
                default -> "Internal error.";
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