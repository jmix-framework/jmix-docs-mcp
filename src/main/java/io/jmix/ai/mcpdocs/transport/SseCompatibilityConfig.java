package io.jmix.ai.mcpdocs.transport;

import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.customizer.McpServerCustomizer;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerProperties;
import org.springframework.ai.mcp.server.webmvc.transport.WebMvcSseServerTransportProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

/**
 * Registers an additional SSE transport alongside the primary Streamable HTTP transport.
 * This provides backward compatibility for clients that only support the deprecated SSE protocol.
 * <p>
 * On by default; {@code mcp.server.sse-compat.enabled=false} turns it off.
 * <p>
 * Creates a separate MCP server instance for SSE transport with the same tool registrations
 * as the primary Streamable HTTP server.
 */
// The legacy SSE transport is deprecated for removal in Spring AI 2.x; it stays here for old clients.
@SuppressWarnings("removal")
@Configuration
@ConditionalOnProperty(name = "mcp.server.sse-compat.enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(SseCompatProperties.class)
public class SseCompatibilityConfig {

    private static final Logger logger = LoggerFactory.getLogger(SseCompatibilityConfig.class);

    /**
     * Holds both the SSE transport provider and its MCP server.
     * Wrapping them together avoids exposing {@link WebMvcSseServerTransportProvider} as
     * a standalone bean, which would conflict with the auto-configured Streamable HTTP
     * transport (Spring expects a single {@code McpServerTransportProviderBase} bean).
     */
    public record SseServerHolder(WebMvcSseServerTransportProvider transport, McpSyncServer server) {

        /**
         * Closes the legacy SSE server when the context closes: its remaining sessions and their keep-alive pings.
         * Open streams themselves end earlier, when the web server shuts down.
         */
        public void close() {
            server.closeGracefully();
        }
    }

    @Bean(destroyMethod = "close")
    public SseServerHolder sseServerHolder(
            @Qualifier("mcpServerJsonMapper") JsonMapper jsonMapper,
            SseCompatProperties sseProps,
            McpServerProperties serverProperties,
            ObjectProvider<List<McpServerFeatures.SyncToolSpecification>> toolSpecs,
            ObjectProvider<McpServerCustomizer<McpServer.SyncSpecification<?>>> customizers
    ) {
        logger.info("Registering SSE compatibility transport: sseEndpoint={}, messageEndpoint={}, keepAliveInterval={}",
                sseProps.getSseEndpoint(), sseProps.getMessageEndpoint(), sseProps.getKeepAliveInterval());

        WebMvcSseServerTransportProvider sseTransport = WebMvcSseServerTransportProvider.builder()
                .jsonMapper(new JacksonMcpJsonMapper(jsonMapper))
                .sseEndpoint(sseProps.getSseEndpoint())
                .messageEndpoint(sseProps.getMessageEndpoint())
                .keepAliveInterval(sseProps.getKeepAliveInterval())
                .build();

        var spec = McpServer.sync(sseTransport)
                .serverInfo(serverProperties.getName(), serverProperties.getVersion())
                // Same timeout as the Streamable HTTP server; it also bounds how long a keep-alive
                // ping waits for the client's response (the SDK default would be 10s).
                .requestTimeout(serverProperties.getRequestTimeout())
                .capabilities(McpSchema.ServerCapabilities.builder()
                        .tools(true)
                        .build());
        // The same customizers as the auto-configured Streamable HTTP server: Spring AI's immediate execution, which
        // runs a tool call on the request thread (so that the client's address is known), and lenient tool inputs
        customizers.orderedStream().forEach(customizer -> customizer.customize(spec));

        // Several beans may contribute tool lists (annotated @McpTool methods, ToolCallback beans):
        // merge them the same way the auto-configured Streamable HTTP server does.
        List<McpServerFeatures.SyncToolSpecification> tools = toolSpecs.stream().flatMap(List::stream).toList();
        if (!tools.isEmpty()) {
            spec.tools(tools);
        }
        logger.info("SSE compatibility MCP server tools: {}", tools.size());

        McpSyncServer server = spec.build();
        logger.info("SSE compatibility MCP server started");

        return new SseServerHolder(sseTransport, server);
    }

    @Bean
    public RouterFunction<ServerResponse> sseMcpRouterFunction(SseServerHolder holder) {
        return holder.transport().getRouterFunction();
    }
}
