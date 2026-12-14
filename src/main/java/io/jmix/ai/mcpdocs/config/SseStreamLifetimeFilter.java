package io.jmix.ai.mcpdocs.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;

import java.io.IOException;
import java.time.Duration;

/**
 * Puts an upper bound on the lifetime of long-lived MCP SSE streams.
 * <p>
 * The MCP WebMvc transports open their SSE streams with no async timeout ({@code Duration.ZERO}),
 * so a stream lives for as long as writes to it succeed. Keep-alive pings release streams whose
 * client is gone, but nothing bounds a stream whose peer keeps the connection open without being
 * useful. This filter overrides the async timeout of the stream right after the transport has
 * started it; on timeout the transport completes the stream and releases the connection.
 * <ul>
 *     <li>Streamable HTTP {@code GET} listening stream: bounded by default. The session is not
 *     affected; per the MCP specification the client simply opens a new listening stream.</li>
 *     <li>Legacy SSE stream: unbounded by default. Its session lives only as long as the stream,
 *     so closing it makes the client re-initialize, which older SSE-only clients may not do.</li>
 * </ul>
 * The lifetime must exceed the stream's keep-alive interval: a keep-alive ping is then written
 * (and the response committed) before the timeout, so the stream ends with a clean end of stream
 * instead of an error status.
 */
@Component
public class SseStreamLifetimeFilter extends OncePerRequestFilter {

    private static final Logger logger = LoggerFactory.getLogger(SseStreamLifetimeFilter.class);

    private final String mcpEndpoint;
    private final Duration listeningStreamMaxLifetime;
    private final String sseEndpoint;
    private final Duration sseStreamMaxLifetime;

    public SseStreamLifetimeFilter(
            @Value("${spring.ai.mcp.server.streamable-http.mcp-endpoint:/mcp}") String mcpEndpoint,
            @Value("${mcp.server.streamable-http.listening-stream-max-lifetime:30m}") Duration listeningStreamMaxLifetime,
            @Value("${mcp.server.sse-compat.sse-endpoint:/sse}") String sseEndpoint,
            @Value("${mcp.server.sse-compat.stream-max-lifetime:#{null}}") Duration sseStreamMaxLifetime,
            @Value("${spring.ai.mcp.server.streamable-http.keep-alive-interval:#{null}}") Duration listeningKeepAlive,
            @Value("${mcp.server.sse-compat.keep-alive-interval:30s}") Duration sseKeepAlive) {
        requireLongerThanKeepAlive(listeningStreamMaxLifetime, listeningKeepAlive,
                "mcp.server.streamable-http.listening-stream-max-lifetime",
                "spring.ai.mcp.server.streamable-http.keep-alive-interval");
        requireLongerThanKeepAlive(sseStreamMaxLifetime, sseKeepAlive,
                "mcp.server.sse-compat.stream-max-lifetime", "mcp.server.sse-compat.keep-alive-interval");
        this.mcpEndpoint = mcpEndpoint;
        this.listeningStreamMaxLifetime = listeningStreamMaxLifetime;
        this.sseEndpoint = sseEndpoint;
        this.sseStreamMaxLifetime = sseStreamMaxLifetime;
        logger.info("MCP SSE stream max lifetime: {} listening stream {}, {} stream {}",
                mcpEndpoint, describe(listeningStreamMaxLifetime), sseEndpoint, describe(sseStreamMaxLifetime));
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"GET".equals(request.getMethod()) || maxLifetimeFor(request) == null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        chain.doFilter(request, response);

        // Still inside the dispatch that started async processing, so the timeout may be changed here
        if (request.isAsyncStarted()) {
            request.getAsyncContext().setTimeout(maxLifetimeFor(request).toMillis());
        }
    }

    /**
     * The stream timeout ends in an {@link AsyncRequestTimeoutException} after the stream has been
     * completed. Its response is already committed, so there is nothing left to send: mark it as
     * handled instead of letting the default resolver log two warnings per closed stream.
     */
    @Bean
    static HandlerExceptionResolver sseStreamTimeoutResolver(SseStreamLifetimeFilter filter) {
        return new SseStreamTimeoutResolver(filter);
    }

    // Ordered before Spring MVC's default resolvers, which would otherwise handle (and log) it first
    private record SseStreamTimeoutResolver(SseStreamLifetimeFilter filter) implements HandlerExceptionResolver, Ordered {

        @Override
        public ModelAndView resolveException(HttpServletRequest request, HttpServletResponse response,
                                             Object handler, Exception ex) {
            if (ex instanceof AsyncRequestTimeoutException && response.isCommitted()
                    && filter.maxLifetimeFor(request) != null) {
                logger.debug("SSE stream {} reached its max lifetime", request.getRequestURI());
                return new ModelAndView();
            }
            return null;
        }

        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE;
        }
    }

    private static void requireLongerThanKeepAlive(Duration lifetime, Duration keepAlive,
                                                   String lifetimeProperty, String keepAliveProperty) {
        McpKeepAliveValidator.requirePositive(lifetime, lifetimeProperty);
        if (lifetime != null && (keepAlive == null || lifetime.compareTo(keepAlive) <= 0)) {
            throw new IllegalArgumentException(lifetimeProperty + " (" + lifetime + ") requires " + keepAliveProperty
                    + " to be set and shorter than it, but it is " + keepAlive);
        }
    }

    private Duration maxLifetimeFor(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (path.equals(mcpEndpoint)) {
            return listeningStreamMaxLifetime;
        }
        if (path.equals(sseEndpoint)) {
            return sseStreamMaxLifetime;
        }
        return null;
    }

    private static String describe(Duration lifetime) {
        return lifetime == null ? "unbounded" : lifetime.toString();
    }
}
