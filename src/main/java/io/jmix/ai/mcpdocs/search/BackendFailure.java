package io.jmix.ai.mcpdocs.search;

import org.jspecify.annotations.Nullable;

/**
 * The backend did not deliver a search result. The message is written for the client's LLM; {@link #backendDetail()}
 * holds what the backend actually sent, for the server log only.
 */
public class BackendFailure extends RuntimeException {

    private final SearchOutcome outcome;
    private final @Nullable String backendDetail;

    public BackendFailure(String clientMessage, SearchOutcome outcome, @Nullable String backendDetail,
                          @Nullable Throwable cause) {
        super(clientMessage, cause);
        this.outcome = outcome;
        this.backendDetail = backendDetail;
    }

    public SearchOutcome outcome() {
        return outcome;
    }

    /** What the backend sent (error body, redirect target, unexpected body), abbreviated; never shown to clients. */
    public @Nullable String backendDetail() {
        return backendDetail;
    }
}
