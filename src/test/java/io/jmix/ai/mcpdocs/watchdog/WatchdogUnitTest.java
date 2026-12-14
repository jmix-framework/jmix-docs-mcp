package io.jmix.ai.mcpdocs.watchdog;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WatchdogUnitTest {

    @Test
    void countsCloseWaitSocketsOfThePort() {
        List<String> table = List.of(
                "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode",
                // 0.0.0.0:8080 LISTEN
                "   0: 00000000:1F90 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1001        0 1 1",
                // 172.18.0.5:8080 <- nginx, CLOSE-WAIT
                "   1: 050012AC:1F90 020012AC:D4C2 08 00000000:00000000 00:00000000 00000000  1001        0 2 1",
                "   2: 050012AC:1F90 020012AC:D4C4 08 00000000:00000000 00:00000000 00000000  1001        0 3 1",
                // ESTABLISHED on 8080
                "   3: 050012AC:1F90 020012AC:D4C6 01 00000000:00000000 00:00000000 00000000  1001        0 4 1",
                // CLOSE-WAIT of an outgoing connection to the backend (local port 41000)
                "   4: 050012AC:A028 030012AC:1F91 08 00000000:00000000 00:00000000 00000000  1001        0 5 1");

        assertThat(CloseWaitMetrics.countCloseWait(table, 8080)).isEqualTo(2);
    }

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
}
