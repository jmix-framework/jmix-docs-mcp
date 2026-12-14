package io.jmix.ai.mcpdocs.service;

/** Estimates the tokens of a query: about 4 characters per token for English text. */
public final class TokenEstimator {

    private static final double CHARS_PER_TOKEN = 4.0;

    private TokenEstimator() {
    }

    public static int estimateTokens(String text) {
        return text == null ? 0 : (int) Math.ceil(text.length() / CHARS_PER_TOKEN);
    }
}
