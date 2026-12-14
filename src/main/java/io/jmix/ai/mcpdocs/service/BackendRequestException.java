package io.jmix.ai.mcpdocs.service;

/**
 * Signals that the backend answered the search request with an error status.
 * The message is written for the MCP client's LLM: status line plus the
 * backend-provided reason.
 */
public class BackendRequestException extends RuntimeException {

    private final int statusCode;

    public BackendRequestException(String message, int statusCode, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
    }

    /** HTTP status of the backend response. */
    public int getStatusCode() {
        return statusCode;
    }

    /** The backend refused this particular request (4xx), as opposed to failing itself. */
    public boolean isRejection() {
        return statusCode >= 400 && statusCode < 500;
    }
}
