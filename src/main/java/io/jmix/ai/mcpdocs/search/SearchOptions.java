package io.jmix.ai.mcpdocs.search;

/**
 * Optional parameters of a search, as the backend's /api/v2/search contract names them. Every field may be null; a
 * null field (or a blank version) is left out of the request, so the backend applies its own default. The values are
 * not checked here: the backend owns the contract and rejects invalid ones with a reason that reaches the client.
 */
public record SearchOptions(String jmixVersion, Integer maxResults, Integer tokens) {
}
