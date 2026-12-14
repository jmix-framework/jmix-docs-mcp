package io.jmix.ai.mcpdocs.service;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.apache.commons.lang3.StringUtils.abbreviate;

@Service
public class JmixContentSearchService {

    static final String INVALID_RESPONSE_MESSAGE = "The Jmix docs backend returned an invalid response. Try again later.";

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private final RestClient restClient;

    public JmixContentSearchService(@Qualifier("jmixAiRestClient") RestClient restClient) {
        this.restClient = restClient;
    }

    public String search(String query, SearchOptions options) {
        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("query", query);
        if (options.jmixVersion() != null && !options.jmixVersion().isBlank()) {
            requestBody.put("jmix_version", options.jmixVersion());
        }
        if (options.maxResults() != null) {
            requestBody.put("max_results", options.maxResults());
        }
        if (options.tokens() != null) {
            requestBody.put("tokens", options.tokens());
        }

        String response;
        try {
            response = restClient.post()
                    .uri("/api/v2/search")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(requestBody)
                    .retrieve()
                    // POST redirects are not followed: a 3xx means a wrong backend URL, not a result
                    .onStatus(HttpStatusCode::is3xxRedirection, (request, redirect) -> {
                        throw new BackendRequestException(failureMessage(redirect.getStatusCode().value()),
                                redirect.getStatusCode().value(),
                                "redirect to " + redirect.getHeaders().getLocation(), null);
                    })
                    .body(String.class);
        } catch (RestClientResponseException e) {
            throw toBackendException(e);
        }
        if (!isJsonArray(response)) {
            throw new BackendRequestException(INVALID_RESPONSE_MESSAGE, 200,
                    "not a JSON array: " + abbreviate(String.valueOf(response), 200), null);
        }
        return response;
    }

    private static BackendRequestException toBackendException(RestClientResponseException e) {
        int status = e.getStatusCode().value();
        String backendBody = abbreviate(e.getResponseBodyAsString(), 500);
        if (!BackendRequestException.isRejection(status)) {
            // 5xx bodies may carry internals not meant for MCP clients: they go to the log only
            return new BackendRequestException(failureMessage(status), status, backendBody, e);
        }
        // the reason is forwarded for validation errors: they are intentional contract texts
        StringBuilder message = new StringBuilder("Jmix docs backend rejected the request (HTTP ")
                .append(statusLine(status)).append(')');
        String reason = extractReason(e.getResponseBodyAsString());
        if (reason != null) {
            message.append(": ").append(reason);
        }
        return new BackendRequestException(message.toString(), status, backendBody, e);
    }

    private static String failureMessage(int status) {
        return "The Jmix docs backend failed (HTTP " + statusLine(status) + "). Try again later.";
    }

    private static String statusLine(int status) {
        // resolved locally: servers may omit the reason phrase from the raw response
        HttpStatus resolved = HttpStatus.resolve(status);
        return resolved != null ? status + " " + resolved.getReasonPhrase() : String.valueOf(status);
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
     * Pulls the rejection reason out of the backend error body: {@code detail}
     * of a ProblemDetail response or {@code message} of the classic Spring Boot
     * error JSON. Returns null when the body carries neither.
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
