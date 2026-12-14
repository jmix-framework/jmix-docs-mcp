package io.jmix.ai.mcpdocs.monitoring;

import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mockStatic;

class TcpConnectionStatesTest {

    @Test
    void countsCloseWaitSocketsOfThePort() {
        List<String> table = List.of(
                "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode",
                // 0.0.0.0:8080 LISTEN
                "   0: 00000000:1F90 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1001        0 1 1",
                // 172.18.0.5:8080 <- proxy, CLOSE-WAIT
                "   1: 050012AC:1F90 020012AC:D4C2 08 00000000:00000000 00:00000000 00000000  1001        0 2 1",
                "   2: 050012AC:1F90 020012AC:D4C4 08 00000000:00000000 00:00000000 00000000  1001        0 3 1",
                // ESTABLISHED on 8080
                "   3: 050012AC:1F90 020012AC:D4C6 01 00000000:00000000 00:00000000 00000000  1001        0 4 1",
                // CLOSE-WAIT still in the accept queue (inode 0): not the application's, e.g. an abandoned probe
                "   5: 0100007F:1F90 0100007F:E1C2 08 00000000:00000000 00:00000000 00000000     0        0 0 1",
                // CLOSE-WAIT of an outgoing connection to the backend (local port 41000)
                "   4: 050012AC:A028 030012AC:1F91 08 00000000:00000000 00:00000000 00000000  1001        0 5 1");

        try (MockedStatic<Files> files = mockStatic(Files.class)) {
            files.when(() -> Files.readAllLines(Path.of("/proc/net/tcp"))).thenReturn(table);
            files.when(() -> Files.readAllLines(Path.of("/proc/net/tcp6"))).thenThrow(new IOException("no IPv6"));

            assertThat(TcpConnectionStates.closeWaitCount(8080)).isEqualTo(2);
        }
    }

    @Test
    void isUnknownWhereTheTablesCannotBeRead() {
        try (MockedStatic<Files> files = mockStatic(Files.class)) {
            files.when(() -> Files.readAllLines(Path.of("/proc/net/tcp"))).thenThrow(new IOException("not Linux"));
            files.when(() -> Files.readAllLines(Path.of("/proc/net/tcp6"))).thenThrow(new IOException("not Linux"));

            assertThat(TcpConnectionStates.closeWaitCount(8080)).isEqualTo(-1);
        }
    }
}
