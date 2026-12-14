package io.jmix.ai.mcpdocs.util;

import io.jmix.ai.mcpdocs.admission.RequestLimits;
import io.jmix.ai.mcpdocs.admission.TokenBudgets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Uses up the limits shared by all clients the way real traffic does: through other clients, each well within its
 * own limit, so the client under test keeps its own quota.
 */
public final class OtherClients {

    private OtherClients() {
    }

    /** Charges {@code tokens} to the shared token budget, at most 100 per other client. */
    public static void spendSharedTokens(TokenBudgets budgets, int tokens) {
        for (int client = 0; tokens > 0; client++) {
            int chunk = Math.min(tokens, 100);
            assertThat(budgets.tryConsume("10.250.0." + client, chunk)).as("shared token budget left").isEmpty();
            tokens -= chunk;
        }
    }

    /** Makes {@code requests} requests against the shared request limit, one per other client. */
    public static void spendSharedRequests(RequestLimits limits, int requests) {
        for (int client = 0; client < requests; client++) {
            assertThat(limits.tryConsume("10.251." + client / 250 + "." + client % 250))
                    .as("shared request limit left").isEmpty();
        }
    }

    /** Uses up what is left of the shared request limit and returns how much that was. */
    public static int remainingSharedRequests(RequestLimits limits) {
        int used = 0;
        while (limits.tryConsume("10.252." + used / 250 + "." + used % 250).isEmpty()) {
            used++;
        }
        return used;
    }
}
