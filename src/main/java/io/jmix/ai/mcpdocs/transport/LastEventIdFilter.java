package io.jmix.ai.mcpdocs.transport;

import io.modelcontextprotocol.spec.HttpHeaders;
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
 * Handles {@code GET} requests that carry {@code Last-Event-ID}, which the Streamable HTTP transport cannot serve.
 * <p>
 * Spring AI 2.1.0 {@code WebMvcStreamableServerTransportProvider} sends such a GET to a replay branch.
 * MCP SDK 2.2.0 {@code McpStreamableServerSession.replay()} always returns nothing, so the branch writes nothing
 * and does not register a listening stream. The request hangs with no response headers. Keep-alive never pings
 * it, so when the client or nginx drops the connection, its socket stays in CLOSE-WAIT forever.
 * <p>
 * TypeScript MCP clients send this header in two cases. The server tells them apart by the event id:
 * <ul>
 *     <li><b>Reconnecting the listening stream</b>, after a network error (all versions) or after the server ended
 *     the stream (SDK 1.23 and later). Events on that stream have ids of the form {@code <stream id>_<uuid>}.
 *     The header is removed, so the request opens a normal listening stream: it is registered with the session,
 *     receives server messages and keep-alive pings, and is released when the client is gone.</li>
 *     <li><b>Resuming a POST response stream</b>, after every tool call (SDK 1.23.x) or after a JSON-RPC error
 *     response (SDK 1.24 and later). The server sends the response on that stream with the session id as the event
 *     id. The request gets 204 No Content, and the client stops resuming. Opening a listening stream instead would
 *     replace the client's real one; the client then reconnects that one, which replaces this one in turn, and the
 *     two keep replacing each other.</li>
 * </ul>
 * Revisit this filter when the SDK implements {@code replay()} or Spring AI starts registering a listening stream
 * after replay (as the SDK's own servlet transport does): replay would then work and this filter would hide it.
 * The same applies if tools start sending notifications on POST streams, because their events use
 * {@code <stream id>_<uuid>} ids too.
 */
@Component
public class LastEventIdFilter extends OncePerRequestFilter {

    private static final Logger logger = LoggerFactory.getLogger(LastEventIdFilter.class);

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"GET".equalsIgnoreCase(request.getMethod()) || request.getHeader(HttpHeaders.LAST_EVENT_ID) == null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String lastEventId = request.getHeader(HttpHeaders.LAST_EVENT_ID);
        if (lastEventId.equals(request.getHeader(HttpHeaders.MCP_SESSION_ID))) {
            logger.debug("Nothing to resume for POST stream of session {}: 204", lastEventId);
            response.setStatus(HttpServletResponse.SC_NO_CONTENT);
            return;
        }
        logger.debug("Ignoring {} header of GET {}", HttpHeaders.LAST_EVENT_ID, request.getRequestURI());
        filterChain.doFilter(new WithoutLastEventId(request), response);
    }

    private static final class WithoutLastEventId extends HttpServletRequestWrapper {

        private WithoutLastEventId(HttpServletRequest request) {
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
            return HttpHeaders.LAST_EVENT_ID.equalsIgnoreCase(name);
        }
    }
}
