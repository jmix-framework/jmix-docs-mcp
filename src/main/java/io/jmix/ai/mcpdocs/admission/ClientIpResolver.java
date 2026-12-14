package io.jmix.ai.mcpdocs.admission;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * The address the limits are charged to: the first {@code X-Forwarded-For} entry, else {@code X-Real-IP}, else the
 * connection's remote address. The headers are trusted as they come, so the reverse proxy in front of the server
 * must replace them (see README, "Reverse proxy").
 * <p>
 * The address is read from the HTTP request bound to the current thread. A call handled on another thread has no
 * request, and is charged to {@value #UNKNOWN}, which all such calls share.
 */
@Component
public class ClientIpResolver {

    private static final String UNKNOWN = "unknown";

    public String currentClientIp() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return UNKNOWN;
        }
        HttpServletRequest request = attributes.getRequest();
        String forwardedFor = request.getHeader("X-Forwarded-For");
        if (isAddress(forwardedFor)) {
            return forwardedFor.split(",")[0].trim();
        }
        String realIp = request.getHeader("X-Real-IP");
        if (isAddress(realIp)) {
            return realIp.trim();
        }
        String remote = request.getRemoteAddr();
        return remote != null ? remote : UNKNOWN;
    }

    private static boolean isAddress(String header) {
        return header != null && !header.isBlank() && !UNKNOWN.equalsIgnoreCase(header.trim());
    }
}
