package io.jmix.ai.mcpdocs.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;

/**
 * Removes the {@code Last-Event-ID} header from GET requests, so that a client reconnecting
 * {@code GET /mcp} gets a new listening stream.
 * <p>
 * The Streamable HTTP transport sends a GET with {@code Last-Event-ID} to its replay branch. The server
 * keeps no event history, so the replay is always empty and no listening stream is registered: nothing is
 * written, not even the response headers, and the request hangs. Keep-alive never pings such a request,
 * so when the client or nginx drops the connection, its socket stays in CLOSE-WAIT forever.
 * TypeScript MCP clients (SDK 1.23 and later) send {@code Last-Event-ID} on every reconnect of the stream.
 * <p>
 * Without the header the request opens a normal listening stream: it is answered right away, receives
 * server messages and keep-alive pings, and is released when the client is gone. Remove this filter
 * if an event store is ever configured for the transport.
 */
@Component
public class LastEventIdFilter extends OncePerRequestFilter {

    static final String LAST_EVENT_ID = "Last-Event-ID";

    private static final Logger logger = LoggerFactory.getLogger(LastEventIdFilter.class);

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"GET".equals(request.getMethod()) || request.getHeader(LAST_EVENT_ID) == null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (logger.isDebugEnabled()) {
            logger.debug("Ignoring {} header of GET {}", LAST_EVENT_ID, request.getRequestURI());
        }
        filterChain.doFilter(new WithoutLastEventId(request), response);
    }

    private static final class WithoutLastEventId extends HttpServletRequestWrapper {

        WithoutLastEventId(HttpServletRequest request) {
            super(request);
        }

        @Override
        public String getHeader(String name) {
            return isLastEventId(name) ? null : super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            return isLastEventId(name) ? Collections.emptyEnumeration() : super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            return Collections.enumeration(Collections.list(super.getHeaderNames()).stream()
                    .filter(name -> !isLastEventId(name))
                    .toList());
        }

        private static boolean isLastEventId(String name) {
            return LAST_EVENT_ID.equalsIgnoreCase(name);
        }
    }
}
