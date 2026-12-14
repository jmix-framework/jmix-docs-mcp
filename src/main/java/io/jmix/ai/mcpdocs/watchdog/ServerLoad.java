package io.jmix.ai.mcpdocs.watchdog;

import io.jmix.ai.mcpdocs.monitoring.TcpConnectionStates;
import org.apache.coyote.AbstractProtocol;
import org.apache.tomcat.util.threads.ThreadPoolExecutor;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.WebServer;

import java.util.function.Supplier;

/**
 * Connections and request threads of the main Tomcat connector at one moment, so that the watchdog can tell why a
 * probe failed: a broken server, which a restart fixes, or an overloaded one, which a restart does not.
 *
 * @param closeWait connections of the main port in CLOSE-WAIT, or -1 if unknown (not Linux)
 */
public record ServerLoad(long connections, int maxConnections, int busyThreads, int maxThreads, long closeWait) {

    /** Tomcat accepts no more connections. */
    public boolean connectionsFull() {
        return maxConnections > 0 && connections >= maxConnections;
    }

    /** Every request thread is busy, mostly with tool calls waiting for the backend. */
    public boolean threadsFull() {
        return maxThreads > 0 && busyThreads >= maxThreads;
    }

    /**
     * A noticeable share of the connections belongs to clients that are gone (leaked streams): a restart releases
     * them. With working keep-alive a gone client stays in CLOSE-WAIT for at most one ping interval, so more than
     * 10% is not normal churn. Unknown counts as leaked, so without the information the watchdog restarts as it
     * would for any connection limit.
     */
    public boolean connectionsLeaked() {
        return closeWait < 0 || closeWait * 10 > connections;
    }

    /**
     * The server is busy with live clients: every thread works while connections are left, or the connection limit
     * is reached by clients that are still there. A restart would only drop every session, and clients would come
     * back to the same load.
     */
    public boolean overloaded() {
        return threadsFull() && !connectionsFull() || connectionsFull() && !connectionsLeaked();
    }

    @Override
    public String toString() {
        return "connections " + connections + "/" + maxConnections
                + (closeWait >= 0 ? " (" + closeWait + " in CLOSE-WAIT)" : "")
                + ", busy threads " + busyThreads + "/" + maxThreads;
    }

    /** Reads the load of the given server, or returns {@code null} if it is not a Tomcat with a known executor. */
    public static Supplier<ServerLoad> readerFor(WebServer webServer) {
        if (!(webServer instanceof TomcatWebServer tomcat)
                || !(tomcat.getTomcat().getConnector().getProtocolHandler() instanceof AbstractProtocol<?> protocol)) {
            return () -> null;
        }
        int port = webServer.getPort();
        return () -> protocol.getExecutor() instanceof ThreadPoolExecutor executor
                ? new ServerLoad(protocol.getConnectionCount(), protocol.getMaxConnections(),
                        executor.getActiveCount(), executor.getMaximumPoolSize(), TcpConnectionStates.closeWaitCount(port))
                : null;
    }
}
