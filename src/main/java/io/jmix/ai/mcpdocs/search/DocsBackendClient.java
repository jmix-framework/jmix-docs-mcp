package io.jmix.ai.mcpdocs.search;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.apache.commons.lang3.StringUtils.abbreviate;

/**
 * Calls the docs backend's /api/v2/search and returns its JSON array of snippets as is. Every way the call can fail
 * ends here as a {@link BackendFailure} that says what happened ({@link SearchOutcome}) and what the client may see.
 */
@Service
public class DocsBackendClient {

    private static final String INVALID_RESPONSE_MESSAGE =
            "The Jmix docs backend returned an invalid response. Try again later.";
    private static final String UNAVAILABLE_MESSAGE =
            "The Jmix docs backend is unavailable or did not answer in time. Try again later.";

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private final RestClient restClient;

    public DocsBackendClient(@Qualifier("jmixAiRestClient") RestClient restClient) {
        this.restClient = restClient;
    }

    public String search(String query, SearchOptions options) {
        String response;
        try {
            response = restClient.post()
                    .uri("/api/v2/search")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(requestBody(query, options))
                    .retrieve()
                    // POST redirects are not followed: a 3xx means a wrong backend URL, not a result
                    .onStatus(HttpStatusCode::is3xxRedirection, (request, redirect) -> {
                        int status = redirect.getStatusCode().value();
                        throw new BackendFailure(failureMessage(status), SearchOutcome.BACKEND_ERROR,
                                "redirect to " + redirect.getHeaders().getLocation(), null);
                    })
                    .body(String.class);
        } catch (RestClientResponseException e) {
            throw errorResponse(e);
        } catch (ResourceAccessException e) {
            throw new BackendFailure(UNAVAILABLE_MESSAGE, SearchOutcome.BACKEND_UNREACHABLE, null, e);
        } catch (RestClientException e) {
            // RestClient reports a read timeout or a reset while reading the status as a plain RestClientException
            // caused by an (Unchecked)IOException
            throw hasIoCause(e)
                    ? new BackendFailure(UNAVAILABLE_MESSAGE, SearchOutcome.BACKEND_UNREACHABLE, null, e)
                    : new BackendFailure(INVALID_RESPONSE_MESSAGE, SearchOutcome.BACKEND_ERROR, null, e);
        }
        if (!isJsonArray(response)) {
            throw new BackendFailure(INVALID_RESPONSE_MESSAGE, SearchOutcome.BACKEND_ERROR,
                    "not a JSON array: " + abbreviate(String.valueOf(response), 200), null);
        }
        return response;
    }

    private static Map<String, Object> requestBody(String query, SearchOptions options) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", query);
        if (options.jmixVersion() != null && !options.jmixVersion().isBlank()) {
            body.put("jmix_version", options.jmixVersion());
        }
        if (options.maxResults() != null) {
            body.put("max_results", options.maxResults());
        }
        if (options.tokens() != null) {
            body.put("tokens", options.tokens());
        }
        return body;
    }

    /**
     * Only validation errors (400, 422) are the client's fault, and only their reason is passed on: it is a
     * contract text. Any other status (404 from a wrong URL, 401/403, 429, 5xx) means the backend is misconfigured
     * or failing, and its body may carry internals, so it goes to the log only.
     */
    private static BackendFailure errorResponse(RestClientResponseException e) {
        int status = e.getStatusCode().value();
        String backendBody = abbreviate(e.getResponseBodyAsString(), 500);
        if (status != 400 && status != 422) {
            return new BackendFailure(failureMessage(status), SearchOutcome.BACKEND_ERROR, backendBody, e);
        }
        String message = "Jmix docs backend rejected the request (HTTP " + statusLine(status) + ")";
        String reason = extractReason(e.getResponseBodyAsString());
        return new BackendFailure(reason != null ? message + ": " + reason : message,
                SearchOutcome.BACKEND_REJECTED, backendBody, e);
    }

    private static String failureMessage(int status) {
        return "The Jmix docs backend failed (HTTP " + statusLine(status) + "). Try again later.";
    }

    private static String statusLine(int status) {
        // resolved locally: servers may omit the reason phrase from the raw response
        HttpStatus resolved = HttpStatus.resolve(status);
        return resolved != null ? status + " " + resolved.getReasonPhrase() : String.valueOf(status);
    }

    private static boolean hasIoCause(Throwable e) {
        for (Throwable cause = e.getCause(); cause != null; cause = cause.getCause()) {
            if (cause instanceof IOException || cause instanceof UncheckedIOException) {
                return true;
            }
        }
        return false;
    }

    private static boolean isJsonArray(String body) {
        if (body == null || body.isBlank()) {
            return false;
        }
        try {
            return MAPPER.readTree(body).isArray();
        } catch (Exception notJson) {
            return false;
        }
    }

    /**
     * The rejection reason in the backend's error body: {@code detail} of a ProblemDetail response or
     * {@code message} of the classic Spring Boot error JSON; null when the body carries neither.
     */
    private static String extractReason(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            JsonNode json = MAPPER.readTree(body);
            for (String field : new String[]{"detail", "message"}) {
                JsonNode value = json.get(field);
                if (value != null && value.isString() && !value.asString().isBlank()) {
                    return value.asString();
                }
            }
        } catch (Exception notJson) {
            // no reason: the status line alone is reported
        }
        return null;
    }
}
