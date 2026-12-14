package io.jmix.ai.mcpdocs.watchdog;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class RestartPolicyTest {

    private static final long SECOND = 1_000_000_000L;
    private static final ServerLoad LEAKED = new ServerLoad(3000, 3000, 5, 200, 2000);
    private static final ServerLoad LIVE_CLIENTS = new ServerLoad(3000, 3000, 5, 200, 0);
    private static final ServerLoad THREADS_BUSY = new ServerLoad(500, 3000, 200, 200, 0);

    private final RestartPolicy policy = new RestartPolicy(3, Duration.ofMinutes(10));

    @Test
    void restartsABrokenServerAfterTheThreshold() {
        assertThat(policy.onFailure(LEAKED, 0)).isEqualTo(RestartDecision.WAIT);
        assertThat(policy.onFailure(LEAKED, 30 * SECOND)).isEqualTo(RestartDecision.WAIT);
        assertThat(policy.onFailure(LEAKED, 60 * SECOND)).isEqualTo(RestartDecision.RESTART);
    }

    @Test
    void restartsWhenTheLoadIsUnknown() {
        policy.onFailure(null, 0);
        policy.onFailure(null, 30 * SECOND);
        assertThat(policy.onFailure(null, 60 * SECOND)).isEqualTo(RestartDecision.RESTART);
    }

    @Test
    void waitsOutAnOverloadThenRestarts() {
        policy.onFailure(THREADS_BUSY, 0);
        policy.onFailure(THREADS_BUSY, 30 * SECOND);
        assertThat(policy.onFailure(THREADS_BUSY, 60 * SECOND)).isEqualTo(RestartDecision.WAIT_OVERLOAD);
        assertThat(policy.onFailure(LIVE_CLIENTS, 599 * SECOND)).isEqualTo(RestartDecision.WAIT_OVERLOAD);
        assertThat(policy.onFailure(LIVE_CLIENTS, 600 * SECOND)).isEqualTo(RestartDecision.RESTART);
        assertThat(policy.failingFor(600 * SECOND)).isEqualTo(Duration.ofMinutes(10));
    }

    @Test
    void oneSampleThatLooksLeakedDoesNotRestartABusyServer() {
        // many clients left at once: one snapshot shows CLOSE-WAIT before keep-alive releases them
        policy.onFailure(LIVE_CLIENTS, 0);
        policy.onFailure(LIVE_CLIENTS, 30 * SECOND);
        assertThat(policy.onFailure(LEAKED, 60 * SECOND)).isEqualTo(RestartDecision.WAIT_OVERLOAD);
    }

    @Test
    void aSuccessEndsTheStreak() {
        policy.onFailure(THREADS_BUSY, 0);
        policy.onFailure(THREADS_BUSY, 30 * SECOND);
        assertThat(policy.onSuccess()).isEqualTo(2);
        assertThat(policy.failures()).isZero();

        // the next streak starts afresh: neither the earlier overload nor its start time carry over
        policy.onFailure(LEAKED, 700 * SECOND);
        policy.onFailure(LEAKED, 730 * SECOND);
        assertThat(policy.onFailure(LEAKED, 760 * SECOND)).isEqualTo(RestartDecision.RESTART);
        assertThat(policy.failingFor(760 * SECOND)).isEqualTo(Duration.ofSeconds(60));
    }
}
