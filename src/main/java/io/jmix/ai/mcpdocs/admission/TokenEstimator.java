package io.jmix.ai.mcpdocs.admission;

/** Estimates the tokens of a query: about 4 characters per token for English text. */
final class TokenEstimator {

    private static final double CHARS_PER_TOKEN = 4.0;

    private TokenEstimator() {
    }

    static int estimateTokens(String text) {
        return text == null ? 0 : (int) Math.ceil(text.length() / CHARS_PER_TOKEN);
    }
}
