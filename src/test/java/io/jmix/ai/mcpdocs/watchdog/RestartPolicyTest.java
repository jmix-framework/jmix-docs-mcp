package io.jmix.ai.mcpdocs.watchdog;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class RestartPolicyTest {

    private static final ServerLoad LEAKED = new ServerLoad(3000, 3000, 5, 200, 2000);
    private static final ServerLoad LIVE_CLIENTS = new ServerLoad(3000, 3000, 5, 200, 0);
    private static final ServerLoad THREADS_BUSY = new ServerLoad(500, 3000, 200, 200, 0);

    private final RestartPolicy policy = new RestartPolicy(3, Duration.ofMinutes(10));

    @Test
    void restartsABrokenServerAfterTheThreshold() {
        assertThat(policy.onFailure(LEAKED)).isEqualTo(RestartDecision.WAIT);
        assertThat(policy.onFailure(LEAKED)).isEqualTo(RestartDecision.WAIT);
        assertThat(policy.onFailure(LEAKED)).isEqualTo(RestartDecision.RESTART);
    }

    @Test
    void restartsWhenTheLoadIsUnknown() {
        policy.onFailure(null);
        policy.onFailure(null);
        assertThat(policy.onFailure(null)).isEqualTo(RestartDecision.RESTART);
    }

    @Test
    void waitsOutAnOverloadThenRestarts() throws Exception {
        RestartPolicy shortGrace = new RestartPolicy(3, Duration.ofMillis(300));
        shortGrace.onFailure(THREADS_BUSY);
        shortGrace.onFailure(THREADS_BUSY);
        assertThat(shortGrace.onFailure(LIVE_CLIENTS)).isEqualTo(RestartDecision.WAIT_OVERLOAD);

        Thread.sleep(400);

        assertThat(shortGrace.onFailure(LIVE_CLIENTS)).isEqualTo(RestartDecision.RESTART);
        assertThat(shortGrace.failingFor()).isGreaterThanOrEqualTo(Duration.ofMillis(300));
    }

    @Test
    void oneSampleThatLooksLeakedDoesNotRestartABusyServer() {
        // many clients left at once: one snapshot shows CLOSE-WAIT before keep-alive releases them
        policy.onFailure(LIVE_CLIENTS);
        policy.onFailure(LIVE_CLIENTS);
        assertThat(policy.onFailure(LEAKED)).isEqualTo(RestartDecision.WAIT_OVERLOAD);
    }

    @Test
    void aSuccessEndsTheStreak() {
        policy.onFailure(THREADS_BUSY);
        policy.onFailure(THREADS_BUSY);
        assertThat(policy.onSuccess()).isEqualTo(2);
        assertThat(policy.failures()).isZero();
        assertThat(policy.failingFor()).isZero();

        // the next streak starts afresh: the earlier overload does not carry over
        policy.onFailure(LEAKED);
        policy.onFailure(LEAKED);
        assertThat(policy.onFailure(LEAKED)).isEqualTo(RestartDecision.RESTART);
    }
}
