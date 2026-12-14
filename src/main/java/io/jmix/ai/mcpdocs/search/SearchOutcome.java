package io.jmix.ai.mcpdocs.search;

/** How a search ended: the {@code outcome} tag of the {@code mcp.tool.calls} metric. */
public enum SearchOutcome {

    SUCCESS("success"),
    /** The backend refused the request because of its input (400, 422). */
    BACKEND_REJECTED("backend_rejected"),
    /** The backend answered with another error, a redirect, or a body that is not a search result. */
    BACKEND_ERROR("backend_error"),
    /** The backend could not be reached or did not answer: connection refused, unknown host, timeout. */
    BACKEND_UNREACHABLE("backend_unreachable"),
    /** A failure in this server. */
    ERROR("error");

    private final String tag;

    SearchOutcome(String tag) {
        this.tag = tag;
    }

    public String tag() {
        return tag;
    }
}
