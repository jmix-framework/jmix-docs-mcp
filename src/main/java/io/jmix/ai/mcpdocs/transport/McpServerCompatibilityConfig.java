package io.jmix.ai.mcpdocs.transport;

import io.jmix.ai.mcpdocs.SettingChecks;

import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.customizer.McpServerCustomizer;
import org.springframework.ai.mcp.server.webmvc.transport.WebMvcStreamableServerTransportProvider;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerStreamableHttpProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Keeps the MCP contract of the server as it was before the move to MCP SDK 2.x, and bounds
 * the number of Streamable HTTP sessions kept in memory.
 */
@Configuration
public class McpServerCompatibilityConfig {

    private static final Logger logger = LoggerFactory.getLogger(McpServerCompatibilityConfig.class);

    /**
     * MCP SDK 2.x validates tool arguments against the input JSON schema before the tool runs.
     * SDK 0.12.1 did not, and argument binding coerced compatible values, e.g. {@code "maxResults": "5"}.
     * LLM clients send such values regularly, so validation stays off; the tool validates its own input.
     * Applied to the auto-configured Streamable HTTP server here, and to the legacy SSE server by
     * {@link SseCompatibilityConfig}.
     */
    @Bean
    McpServerCustomizer<McpServer.SyncSpecification<?>> lenientToolInputsCustomizer() {
        return McpServerCompatibilityConfig::lenientToolInputs;
    }

    static void lenientToolInputs(McpServer.SyncSpecification<?> spec) {
        spec.validateToolInputs(false);
    }

    /**
     * Streamable HTTP sessions are removed only on {@code DELETE /mcp}, which many clients never send.
     * Without eviction they pile up until the transport's session cap (100 000 by default) is reached,
     * after which every new client gets 503. Sessions with no client request (keep-alive ping replies
     * included) for this long are closed; clients then get 404 and re-initialize.
     * <p>
     * When the Streamable HTTP transport is built, so only with that protocol, startup also fails on a keep-alive
     * interval under a millisecond, which the SDK passes to {@code Flux.interval} unchecked (a zero period would make
     * the keep-alive scheduler spin), and on an idle timeout not longer than the keep-alive interval: sessions of
     * clients that are idle but still connected would be closed between two pings.
     */
    @Bean
    McpServerCustomizer<WebMvcStreamableServerTransportProvider.Builder> sessionIdleTimeoutCustomizer(
            @Value("${mcp.server.streamable-http.session-idle-timeout:30m}") Duration sessionIdleTimeout,
            ObjectProvider<McpServerStreamableHttpProperties> streamableProperties) {
        return builder -> {
            McpServerStreamableHttpProperties streamable = streamableProperties.getIfAvailable();
            checkSessionIdleTimeout(sessionIdleTimeout, streamable != null ? streamable.getKeepAliveInterval() : null);
            logger.info("Streamable HTTP session idle timeout: {}", sessionIdleTimeout);
            builder.sessionIdleTimeout(sessionIdleTimeout);
        };
    }

    private static void checkSessionIdleTimeout(Duration sessionIdleTimeout, Duration keepAlive) {
        SettingChecks.requirePositive(sessionIdleTimeout, "mcp.server.streamable-http.session-idle-timeout");
        if (keepAlive == null) {
            return;
        }
        SettingChecks.requirePositive(keepAlive, "spring.ai.mcp.server.streamable-http.keep-alive-interval");
        if (sessionIdleTimeout.compareTo(keepAlive) <= 0) {
            throw new IllegalArgumentException("mcp.server.streamable-http.session-idle-timeout (" + sessionIdleTimeout
                    + ") must be longer than spring.ai.mcp.server.streamable-http.keep-alive-interval (" + keepAlive + ")");
        }
    }

    /**
     * Spring AI 2.x generates tool input schemas with a top-level {@code "$schema"} (JSON Schema
     * draft 2020-12), which SDK 0.12.1 did not publish. Some clients reject or fail to load schemas
     * that declare a draft, so the key is removed from every tool specification bean.
     * Both the Streamable HTTP and the legacy SSE server read their tools from these beans.
     */
    @Bean
    static BeanPostProcessor toolInputSchemaCompatibilityPostProcessor() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof List<?> list && !list.isEmpty()
                        && list.stream().allMatch(McpServerFeatures.SyncToolSpecification.class::isInstance)) {
                    return list.stream()
                            .map(McpServerFeatures.SyncToolSpecification.class::cast)
                            .map(McpServerCompatibilityConfig::withoutSchemaDeclaration)
                            .toList();
                }
                return bean;
            }
        };
    }

    private static McpServerFeatures.SyncToolSpecification withoutSchemaDeclaration(
            McpServerFeatures.SyncToolSpecification spec) {
        McpSchema.Tool tool = spec.tool();
        if (tool.inputSchema() == null || !tool.inputSchema().containsKey("$schema")) {
            return spec;
        }
        Map<String, Object> inputSchema = new LinkedHashMap<>(tool.inputSchema());
        inputSchema.remove("$schema");
        McpSchema.Tool compatibleTool = new McpSchema.Tool(tool.name(), tool.title(), tool.description(),
                inputSchema, tool.outputSchema(), tool.annotations(), tool.meta(), tool.icons());
        return new McpServerFeatures.SyncToolSpecification(compatibleTool, spec.callHandler());
    }
}
