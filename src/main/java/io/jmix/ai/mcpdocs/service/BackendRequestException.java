package io.jmix.ai.mcpdocs.service;

import org.jspecify.annotations.Nullable;

/**
 * Signals that the backend did not deliver a usable search result: an error status, a redirect, or a body that is
 * not the expected JSON array. The message is written for the MCP client's LLM; {@link #getBackendDetail()} holds
 * what the backend actually sent, for the server log only.
 */
public class BackendRequestException extends RuntimeException {

    private final int statusCode;
    private final @Nullable String backendDetail;

    public BackendRequestException(String message, int statusCode, @Nullable String backendDetail,
                                   @Nullable Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
        this.backendDetail = backendDetail;
    }

    public BackendRequestException(String message, int statusCode, @Nullable Throwable cause) {
        this(message, statusCode, null, cause);
    }

    /** HTTP status of the backend response. */
    public int getStatusCode() {
        return statusCode;
    }

    /** What the backend sent (error body, redirect target, unexpected body), abbreviated; never shown to clients. */
    public @Nullable String getBackendDetail() {
        return backendDetail;
    }

    /** The backend refused this particular request because of its input, as opposed to failing itself. */
    public boolean isRejection() {
        return isRejection(statusCode);
    }

    /**
     * Only validation errors count as the client's fault. Other 4xx (404 from a wrong URL, 401/403, 429 throttling)
     * mean the backend is misconfigured or overloaded, like a 5xx.
     */
    static boolean isRejection(int statusCode) {
        return statusCode == 400 || statusCode == 422;
    }
}
