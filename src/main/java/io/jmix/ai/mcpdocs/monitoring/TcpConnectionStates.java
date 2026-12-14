package io.jmix.ai.mcpdocs.monitoring;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Counts this process's TCP sockets by state from {@code /proc/net/tcp} and {@code /proc/net/tcp6}. These are the
 * tables of the container's own network namespace, which a host-level node_exporter does not see.
 */
public final class TcpConnectionStates {

    private static final List<Path> TCP_TABLES = List.of(Path.of("/proc/net/tcp"), Path.of("/proc/net/tcp6"));
    private static final String CLOSE_WAIT = "08";

    private TcpConnectionStates() {
    }

    /**
     * Sockets of the given local port in CLOSE-WAIT: clients that are gone while the server has not closed their
     * connections. Returns -1 where the tables cannot be read (not Linux).
     */
    public static long closeWaitCount(int port) {
        long count = 0;
        boolean readAny = false;
        for (Path table : TCP_TABLES) {
            try {
                count += countCloseWait(Files.readAllLines(table), port);
                readAny = true;
            } catch (IOException | RuntimeException e) {
                // not Linux, or no IPv6
            }
        }
        return readAny ? count : -1;
    }

    /**
     * Counts rows of a {@code /proc/net/tcp} table whose local port is {@code port}, whose state is CLOSE-WAIT and
     * which belong to an accepted socket. Connections still waiting in the accept queue have inode 0: they are not
     * the application's yet, and Tomcat does not count them either.
     * Row format: {@code sl local_address rem_address st tx:rx tr:when retrnsmt uid timeout inode ...}.
     */
    private static long countCloseWait(List<String> lines, int port) {
        long count = 0;
        for (String line : lines) {
            String[] fields = line.trim().split("\\s+");
            if (fields.length < 10 || !fields[0].endsWith(":")) {
                continue; // header
            }
            String local = fields[1];
            int colon = local.lastIndexOf(':');
            if (colon > 0 && Integer.parseInt(local.substring(colon + 1), 16) == port && CLOSE_WAIT.equals(fields[3])
                    && !"0".equals(fields[9])) {
                count++;
            }
        }
        return count;
    }
}
