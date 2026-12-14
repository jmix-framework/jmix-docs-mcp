package io.jmix.ai.mcpdocs.util;

/** Names of the headers the client IP is read from. */
public final class McpHttpHeaders {

    private McpHttpHeaders() {
    }

    public static final String X_FORWARDED_FOR = "X-Forwarded-For";
    public static final String X_REAL_IP = "X-Real-IP";
}
