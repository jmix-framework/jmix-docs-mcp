package io.jmix.ai.mcpdocs.watchdog;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WatchdogUnitTest {

    @Test
    void splitsThreadDumpBetweenThreads() {
        String thread = "\"worker\" #1 RUNNABLE\n" + "\tat x.Y.z(Y.java:1)\n".repeat(400);
        String dump = (thread + "\n\n").repeat(20);

        List<String> chunks = SelfProbeWatchdog.threadDumpChunks(dump);

        assertThat(chunks).hasSizeGreaterThan(1)
                .allSatisfy(chunk -> assertThat(chunk).startsWith("\"worker\"").hasSizeLessThan(64 * 1024 + thread.length() + 2));
        assertThat(String.join("", chunks).split("\"worker\"")).hasSize(21);
    }

    @Test
    void rejectsTimeoutsThatTruncateToZeroMillis() {
        WatchdogProperties properties = new WatchdogProperties();

        assertThatThrownBy(() -> properties.setTimeout(Duration.ofNanos(500_000)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setInterval(Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void exitsWithCodeTwo() {
        // documented for operators (README, alert rules); keep it stable
        assertThat(SelfProbeWatchdog.EXIT_CODE).isEqualTo(2);
    }

    @Test
    void tellsOverloadFromABrokenServer() {
        // every thread busy, connections left: a slow backend
        assertThat(load(10, 3000, 200, 200, 0).overloaded()).isTrue();
        // connection limit reached by live clients, a few leaving (normal churn within one keep-alive interval)
        assertThat(load(3000, 3000, 5, 200, 300).overloaded()).isTrue();
        // connection limit reached, more than 10% leaked streams: restart
        assertThat(load(3000, 3000, 5, 200, 301).overloaded()).isFalse();
        assertThat(load(3000, 3000, 5, 200, 2000).overloaded()).isFalse();
        // connection limit reached, CLOSE-WAIT unknown (not Linux): restart, as before
        assertThat(load(3000, 3000, 5, 200, -1).overloaded()).isFalse();
        // neither limit reached, yet the probe fails (file descriptors, a wedged acceptor): restart
        assertThat(load(10, 3000, 5, 200, 0).overloaded()).isFalse();
        // everything full and leaked: restart
        assertThat(load(3000, 3000, 200, 200, 3000).overloaded()).isFalse();
    }

    private static ServerLoad load(long connections, int maxConnections, int busy, int maxThreads, long closeWait) {
        return new ServerLoad(connections, maxConnections, busy, maxThreads, closeWait);
    }
}
