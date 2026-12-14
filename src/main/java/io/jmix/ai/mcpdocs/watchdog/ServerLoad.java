package io.jmix.ai.mcpdocs.watchdog;

import org.apache.coyote.AbstractProtocol;
import org.apache.tomcat.util.threads.ThreadPoolExecutor;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.WebServer;

import java.util.function.Supplier;

/**
 * Connections and request threads of the main Tomcat connector at one moment, so that the watchdog can tell
 * why a probe failed.
 */
record ServerLoad(long connections, int maxConnections, int busyThreads, int maxThreads) {

    /** Tomcat accepts no more connections: the #12 failure. */
    boolean connectionsFull() {
        return maxConnections > 0 && connections >= maxConnections;
    }

    /** Every request thread is busy, mostly with tool calls waiting for the backend. */
    boolean threadsFull() {
        return maxThreads > 0 && busyThreads >= maxThreads;
    }

    @Override
    public String toString() {
        return "connections " + connections + "/" + maxConnections + ", busy threads " + busyThreads + "/" + maxThreads;
    }

    /** Reads the load of the given server, or returns {@code null} if it is not a Tomcat with a known executor. */
    static Supplier<ServerLoad> readerFor(WebServer webServer) {
        if (!(webServer instanceof TomcatWebServer tomcat)
                || !(tomcat.getTomcat().getConnector().getProtocolHandler() instanceof AbstractProtocol<?> protocol)) {
            return () -> null;
        }
        return () -> protocol.getExecutor() instanceof ThreadPoolExecutor executor
                ? new ServerLoad(protocol.getConnectionCount(), protocol.getMaxConnections(),
                        executor.getActiveCount(), executor.getMaximumPoolSize())
                : null;
    }
}
