package io.jmix.ai.mcpdocs.unit;

import io.modelcontextprotocol.spec.McpStreamableServerSession;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code LastEventIdFilter} relies on the MCP SDK keeping no event history. If this test fails after an
 * upgrade, the SDK can replay events now, and the filter must be revisited: it would hide working replay.
 */
class McpReplayAssumptionTest {

    @Test
    void sessionReplaysNothing() {
        McpStreamableServerSession session = new McpStreamableServerSession(
                "session", null, null, Duration.ofSeconds(1), Map.of(), Map.of());

        assertThat(session.replay("session").collectList().block()).isEmpty();
        assertThat(session.replay("stream_event").collectList().block()).isEmpty();
    }
}
