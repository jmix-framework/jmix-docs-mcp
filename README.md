# Jmix Docs MCP Tool

Minimal MCP server exposing a single tool that searches Jmix content (documentation, training examples, UI samples) via an AI backend with vector search and reranking.
The LLM calls this tool with a free-form text query, and the backend finds the most relevant snippets from the indexed Jmix knowledge base.
Inside the backend, embeddings and a reranker first collect candidate documents, then filter and sort them so that only truly useful fragments remain in the final result.
The calling LLM can optionally pick the Jmix version, cap the number of returned snippets and set an approximate response token budget.
The MCP server simply passes the list of snippets back to the LLM as JSON, without adding extra logic or modifying the content.


## Flow Overview

```mermaid
sequenceDiagram
    participant U as User
    participant A as Agent / LLM
    participant MCP as MCP Server (JmixDocsTool)
    participant Telemetry as McpToolTelemetry
    participant SearchSvc as JmixContentSearchService
    participant Backend as Jmix AI Backend (/api/v2/search)
    participant VS as Vector Store + Reranker

    U->>A: "How to configure Jmix security?"
    A->>MCP: callTool("search-jmix-docs", queryText [, jmixVersion, maxResults, tokens])
    MCP->>Telemetry: executeWithTelemetry(context)
    Telemetry->>SearchSvc: search(queryText, options)
    SearchSvc->>Backend: POST /api/v2/search {query, jmix_version?, max_results?, tokens?}
    Backend->>VS: semantic search + rerank
    VS-->>Backend: relevance-ordered snippets (JSON)
    Backend-->>SearchSvc: JSON String
    SearchSvc-->>Telemetry: JSON String
    Telemetry-->>MCP: CallToolResult(text=JSON)
    MCP-->>A: tool result (snippets JSON)
    A-->>U: answer with citations/snippets

```

## Flow Overview(png)
![schema.png](resources/schema.png)


## MCP Tool

MCP contract (conceptual):

```json
{
  "name": "search-jmix-docs",
  "description": "Search Jmix documentation using semantic search with reranking. Returns relevance-ordered snippets with title, source URL and content.",
  "input": {
    "type": "object",
    "properties": {
      "queryText": {
        "type": "string",
        "description": "Search query for Jmix documentation"
      },
      "jmixVersion": {
        "type": "string",
        "description": "Jmix major version to search: 'v2' or 'v3'. Omit to search the current Jmix release."
      },
      "maxResults": {
        "type": "integer",
        "description": "Maximum total number of returned snippets, 1-50. Omit for the server default."
      },
      "tokens": {
        "type": "integer",
        "description": "Approximate response token budget, 1-100000; the most relevant snippets are kept. Omit to return the full result set."
      }
    },
    "required": ["queryText"]
  }
}
```

## Backend API (internal)

```http
POST /api/v2/search
Content-Type: application/json

{
  "query": "<text>",
  "jmix_version": "v2 | v3, optional",
  "max_results": "1-50, optional",
  "tokens": "1-100000, optional"
}
```

Optional fields are sent only when the corresponding tool argument is provided; the backend
defaults the version to the current Jmix release and returns its default result set otherwise.

Response: a JSON array of relevance-ordered snippets, each with `id`, `title`, `source` and
`content` (returned as raw String to the LLM).

## Transport

The server supports two MCP transports simultaneously:

| Transport | Endpoint | Status |
|-----------|----------|--------|
| **Streamable HTTP** | `POST /mcp` | Primary (recommended) |
| **SSE** | `GET /sse` + `POST /message` | Backward compatibility |

Streamable HTTP is the default per MCP spec 2025-03-26. SSE is kept for legacy clients and can be disabled via `mcp.server.sse-compat.enabled=false`.

## Development
1. Run [Jmix AI Backend](https://github.com/jmix-framework/jmix-ai-backend)
2. Run Application (`./gradlew bootRun`)
3. Add MCP to project.

**Streamable HTTP (recommended):**

- For Claude Code: `claude mcp add --transport http jmixdocs http://localhost:8080/mcp`
- Config:
```json
{
    "jmixdocs": {
      "type": "streamable-http",
      "url": "http://localhost:8080/mcp"
    }
}
```

**SSE (legacy):**

- For Claude Code: `claude mcp add --transport sse jmixdocs http://localhost:8080/sse`
- Config:
```json
{
    "jmixdocs": {
      "type": "sse",
      "url": "http://localhost:8080/sse"
    }
}
```

## Rate Limiting & Validation

Multi-layer protection via `McpRequestValidator`:
- **Per-IP rate limiting** — 300 req/hour (Bucket4j)
- **Global rate limiting** — 800 req/min (DDoS protection)
- **Token budgets** — per-IP and global limits across minute/hour/day windows
- **Input validation** — max query length 10k chars, max estimated tokens 2k

## Limits

| Limit | Value | Where | What uses it |
|-------|-------|-------|--------------|
| Connections | 3000 | `server.tomcat.max-connections` | every open connection, including each open SSE stream |
| Accept queue | 100 | `server.tomcat.accept-count` | connections waiting while Tomcat is at its connection limit |
| Request threads | 200 | `server.tomcat.threads.max` | each running request; a tool call holds one until the backend answers |
| Request queue | unbounded | `server.tomcat.threads.max-queue-capacity` (default) | requests waiting for a free thread |
| File descriptors | 65536 | `ulimits.nofile` in `docker-compose.yml` | one per connection, plus jars and backend sockets |
| Heap / container memory | 512m / 1g, no swap | `JAVA_OPTS` / `mem_limit`, `memswap_limit` | see below |
| MCP sessions | 100 000 | MCP SDK default | Streamable HTTP sessions; idle ones are closed after `mcp.server.streamable-http.session-idle-timeout` (30m) |

**Connections and heap.** An open SSE stream holds no thread, but it holds about 110 KB of heap: Tomcat's buffers plus the transport's objects, measured after a full GC with 3000 open streams. The 512m heap therefore holds about 3000 streams with room for sessions. With Spring Boot's default of 8192 connections, the heap would run out first. Keep-alive pings (30s) release the connections of clients that are gone. To allow more connections, raise `max-connections`, `-Xmx` and `mem_limit` together.

**Memory.** Peak RSS was 653 MB with 2000 open SSE streams, 11 000 sessions and 250 concurrent tool calls. This was measured locally, not in the container. `JAVA_OPTS` sets G1 explicitly, because in a 1 GB container the JVM would otherwise pick SerialGC.

**Threads.** This is the weak spot. A tool call holds a thread for as long as the backend takes: up to 10s to connect plus 60s for each read (`jmix.ai.backend.connect-timeout`, `read-timeout`), and longer if the backend trickles data. The rate limits admit bursts: 800 calls at once globally, 300 per IP. So a single burst of 200 calls against a hung backend takes every thread. Further requests, health checks included, then wait in the unbounded queue instead of being rejected.

## Monitoring

Set up the same way as in [jmix-ai-backend](https://github.com/jmix-framework/jmix-ai-backend): Prometheus for metrics and the OpenTelemetry Collector for logs. Both run on `jmix-ai-network`.

| What | Where |
|------|-------|
| Metrics | `http://jmix-mcp-docs:8090/actuator/prometheus`, on the management port. Docker does not publish it, so it is reachable only inside `jmix-ai-network`. |
| Liveness / readiness | `/livez` and `/readyz` on the main port 8080. The Docker health check and the watchdog use them. `/actuator/health` still answers on 8080 too, for monitors set up earlier. |
| Logs | OTLP to `http://otel-collector:4318/v1/logs` (`OTEL_LOGS_ENDPOINT` in `docker-compose.yml`), and on to Loki, labelled with the service name `mcp-docs` |

Prometheus scrape config:

```yaml
scrape_configs:
  - job_name: mcp-docs
    metrics_path: /actuator/prometheus
    static_configs:
      - targets: ['jmix-mcp-docs:8090']
rule_files:
  - mcp-docs-alerts.yml   # monitoring/prometheus/mcp-docs-alerts.yml
```

The key metrics, all tagged `application="mcp-docs"`:

| Metric | Meaning |
|--------|---------|
| `tomcat_connections_current_connections` / `tomcat_connections_config_max_connections` | open connections (every open SSE stream is one) against the limit |
| `tomcat_threads_busy_threads` / `tomcat_threads_config_max_threads` | request threads in use (tool calls) against the limit |
| `jvm_memory_used_bytes{area="heap"}` | heap; each open SSE stream holds about 110 KB |
| `mcp_tcp_close_wait_connections` | sockets of port 8080 in CLOSE-WAIT: the #12 leak. It is read from the container's own `/proc/net/tcp`, which a host-level node_exporter does not see |
| `mcp_tool_calls_seconds_count{outcome=...}` | tool calls by outcome: `success`; `backend_rejected` (400/422, the client's input); `backend_error` (other 4xx, 5xx, a redirect, or a body that is not a search result); `backend_unreachable` (refused, unknown host, timeout); `error` (a failure in this server) |
| `http_client_requests_seconds_count{uri="/api/v2/search"}` | requests to the AI backend by HTTP `status` and `outcome` (`uri` includes the path of `JMIX_AI_BACKEND_URL`, if it has one) |
| `mcp_watchdog_consecutive_failures` | failed self-probes in a row |
| `process_start_time_seconds` | changes on every restart |

[`monitoring/prometheus/mcp-docs-alerts.yml`](monitoring/prometheus/mcp-docs-alerts.yml) holds the alerting rules:
- the target is down;
- most tool calls fail because of the AI backend (`McpDocsBackendFailing`, critical). `/livez` and the watchdog check only this server, so a dead or misconfigured backend shows only here;
- tool calls fail inside this server (`McpDocsToolInternalErrors`);
- the server restarted;
- the watchdog probe is failing;
- connections are near the limit;
- request threads are almost all busy;
- the heap is almost full;
- CLOSE-WAIT sockets are piling up.

The rules only notify someone once Prometheus loads them (`rule_files`) and has an Alertmanager configured. Both are set up in the deployment configuration, not here.

Alerts on nginx 5xx/504 belong with the nginx configuration (#20).

## Self-healing

Docker's health check only marks a container `unhealthy`, and `restart: unless-stopped` reacts only to the process exiting. So the application watches itself:

1. **Probe.** Every 30s (`mcp.watchdog.interval`) it opens a **new** connection to `/livez` on port 8080. A probe fails if it waits longer than 10s (`mcp.watchdog.timeout`) or gets no 200. The probe goes through the same accept queue, connection limit and request threads as clients, so every #12-like failure makes it fail.
2. **Decide.** After 3 failures in a row (`mcp.watchdog.failure-threshold`), it looks at Tomcat:
   - **Connections at the limit, or request threads free.** This is #12, file descriptors, or a wedged connector. It restarts.
   - **Every request thread busy, connections below the limit.** This is almost always tool calls waiting for a slow or hung AI backend. A restart would not fix that: it would only drop every session, and clients would fill the threads again, every few minutes. So it only logs, and restarts only if this lasts 10 minutes (`mcp.watchdog.busy-threads-grace`), well past the backend timeouts. The `McpDocsThreadsBusy` alert covers this case.
3. **Exit.** Before exiting it logs the reason, the Tomcat load, and a jstack-style thread dump with lock owners, split into parts of at most 64 KB. The dump keeps the evidence that a restart would lose. Then it exits with **code 2**:
   - it shuts down gracefully, which can take up to 30s while open SSE streams are closed;
   - a halt timer, created at startup and armed before the diagnostics, ends the process after 60s if the logging or the shutdown hangs.
4. **Restart.** `restart: unless-stopped` starts the container again. Clients reconnect and re-initialize their sessions.

From the moment the server stops answering to the restart takes about 1.5 to 3 minutes. The watchdog starts probing 60s after startup (`mcp.watchdog.initial-delay`), and `mcp.watchdog.enabled=false` turns it off.

**What it cannot handle.** A JVM so wedged that its own threads stop running cannot restart itself. Catching that needs a probe from outside, for example through nginx (#20).

## Reverse proxy (nginx)

Production traffic for `docs-mcp.jmix.io` goes through nginx. Its configuration is maintained outside this repository. [`deploy/nginx/docs-mcp.jmix.io.conf`](deploy/nginx/docs-mcp.jmix.io.conf) is the reference it should match. It was tested with nginx 1.27 in Docker, not against production. Merge its `upstream` and `location` blocks into the production config and keep the existing `listen`/TLS lines.

**Check these first:**
- **A CDN or load balancer in front of nginx.** If there is one, `$remote_addr` is the CDN's address, so every client would share one rate-limit bucket (300 calls/h). Restore the real client address with the realip module (`set_real_ip_from` with the CDN's ranges, `real_ip_header X-Forwarded-For`, `real_ip_recursive on`) before applying the header settings below.
- **The nginx version.** `http2 on` needs 1.25.1 or later; older versions use `listen 443 ssl http2;`.
- **Where nginx runs.**
  - On the Docker host, it proxies to `127.0.0.1:8080`, through Docker's userland proxy.
  - In a container on `jmix-ai-network`, it proxies to `jmix-mcp-docs:8080`. nginx resolves that name only when it loads the config, so reload nginx after the app container is recreated. nginx 1.27.3+ can re-resolve instead (`resolve`; see the comments in the file).

| Setting | Why |
|---------|-----|
| `proxy_set_header X-Forwarded-For $remote_addr;` | The rate limiter takes the **first** `X-Forwarded-For` entry as the client IP. The common `$proxy_add_x_forwarded_for` keeps the value the client sent first, so any client could choose its own IP and bypass the per-IP limit. (Checked: with that setting, a client sending `X-Forwarded-For: 6.6.6.6` was rate-limited as `6.6.6.6`.) |
| `proxy_buffering off; proxy_cache off; gzip off;` | SSE events and keep-alive pings must pass through as they arrive. |
| `proxy_read_timeout 120s;` (and `proxy_send_timeout`) | Above the 30s keep-alive interval, and above the ~70s a tool call normally takes. A call queued behind busy threads can take longer: the client then gets a 504 while the app may still finish the call. |
| `proxy_connect_timeout 5s;` | A quick 504 `while connecting`, but only when the app's accept queue overflows and nginx connects to the app directly. Through Docker's userland proxy, or while the queue still has room, the connection succeeds and the client waits for the read timeout instead. |
| `keepalive 16; keepalive_timeout 30s;` in the upstream, `proxy_http_version 1.1; proxy_set_header Connection "";` | Upstream keep-alive for the short POST requests. The 30s timeout stays below Tomcat's 60s, so nginx never reuses a connection that Tomcat is closing. |
| `worker_connections 8192;` and `worker_rlimit_nofile 16384;` (minimums) | Every open SSE stream holds two nginx connections (client and upstream). The default of 512 or 1024 per worker would run out long before the app's 3000. |

Only port 8080 is proxied. The management port 8090 (metrics) must never be. `/livez` and `/actuator/health` are available through the proxy for external uptime monitors.

The watchdog cannot restart a JVM that is completely frozen. An external monitor on `https://docs-mcp.jmix.io/livez` at least detects that case.

`docker-compose.yml` publishes port 8080 on all interfaces. Anyone who can reach it directly bypasses nginx and can send any `X-Forwarded-For`. If nginx runs on the same host, publish it on `127.0.0.1:8080:8080` instead; otherwise restrict it with the firewall.

Since #13, healthy SSE streams stay open as long as their clients do, because the keep-alive pings stop nginx's read timeout from cutting them. Expect more long-lived connections than before. `tomcat_connections_current_connections` shows them (see "Monitoring").

## Incident runbook

When the server stops answering (504 from nginx, failing health checks), the watchdog restarts it within a few minutes and logs a thread dump first (see "Self-healing"). Collect this either way. If the server is still hung, do it **before restarting**. After a watchdog restart, it shows why the server hung.
- Run it on the Docker host as a user who can run `docker` and `sudo`.
- The image has a JRE only, so there is no `jstack` or `jcmd`. The thread dump goes to the container log.
- A restart clears the container's OOM flag, so the OOM evidence must be collected first as well.

```bash
C=jmix-mcp-docs
OUT=/var/tmp/mcp-docs-incident-$(date +%Y%m%d-%H%M%S); mkdir -p $OUT
docker inspect -f 'Status={{.State.Status}} OOMKilled={{.State.OOMKilled}} ExitCode={{.State.ExitCode}} Restarts={{.RestartCount}}' $C > $OUT/state.txt
docker events --since 24h --until "$(date +%s)" --filter container=$C > $OUT/events.txt  # oom / die / restart; Docker keeps only the last ~256 events
sudo dmesg -T | grep -iE 'oom|killed process' > $OUT/kernel-oom.txt
PID=$(docker inspect -f '{{.State.Pid}}' $C)
if [ "$PID" -gt 0 ]; then
  sudo cat /proc/$PID/limits > $OUT/limits.txt                                  # Max open files
  sudo ls /proc/$PID/fd | wc -l > $OUT/open-fds.txt
  sudo nsenter -t $PID -n ss -s > $OUT/ss-summary.txt
  sudo nsenter -t $PID -n ss -ltn '( sport = :8080 )' > $OUT/listen.txt         # Recv-Q = accept queue now, Send-Q = its size
  sudo nsenter -t $PID -n ss -Htn state established '( sport = :8080 )' | wc -l > $OUT/established.txt
  sudo nsenter -t $PID -n ss -Htn state close-wait '( sport = :8080 )' | wc -l > $OUT/close-wait.txt
  docker stats --no-stream $C > $OUT/stats.txt
  sudo kill -QUIT $PID; sleep 5                                                 # thread dump into the container log
fi
docker logs --since 2h $C > $OUT/app.log 2>&1
```

Check that `app.log` contains `Full thread dump` (from `kill -QUIT`) if the container was still running. After an automatic restart, `ExitCode` in `state.txt` belongs to the new, running container and is 0. The exit code of the run that ended is in the `die` events in `events.txt`. Then restart (`docker restart jmix-mcp-docs`) and read what was collected:

| What the files show | Limit hit |
|---------------------|-----------|
| In the thread dump, `http-nio-8080-Acceptor` waits in `LimitLatch.countUpOrAwait`; `established.txt` + `close-wait.txt` ≈ 3000 | connections. Many CLOSE-WAIT means streams of clients that are gone were not released; mostly ESTABLISHED means real load |
| `open-fds.txt` is close to "Max open files" in `limits.txt`; `app.log` has "Socket accept failed" / "Too many open files" | file descriptors |
| About 200 `http-nio-8080-exec` threads wait for the backend (`NioSocketImpl.timedRead` under `RestClient`); `listen.txt` Recv-Q near 0 | request threads: the backend is slow or hung |
| `events.txt` has `oom`, `kernel-oom.txt` names java, or `state.txt` shows `OOMKilled=true` | container memory |
| `events.txt` has `die` with `exitCode=3`, and `app.log` has "Terminating due to java.lang.OutOfMemoryError" | Java heap |
| `events.txt` has `die` with `exitCode=2`, and `app.log` has "Watchdog: N consecutive probe failures" followed by a thread dump | the server stopped answering and the watchdog restarted it. Read that thread dump with the rows above (Acceptor, `exec` threads) |
| The server answers, but tool calls fail: `app.log` has `[ERROR] Tool` lines marked `backend_unreachable` or `backend_error`, and `McpDocsBackendFailing` fires | not a limit of this server: the AI backend is down or unreachable. Check `JMIX_AI_BACKEND_URL` and the backend container. A restart of this server does not help. |
| `listen.txt` Recv-Q at its Send-Q, but none of the rows above | unknown: attach the whole directory to the issue |

The nginx error log helps too, but only together with the files above:
- `connect() failed (111: Connection refused)` means the app is down or restarting.
- `upstream timed out ... while connecting` means the app's accept queue overflowed: the connection limit was hit, or file descriptors ran out.
- `upstream timed out ... while reading response header` means the connection was accepted but not answered in 120s. That happens when request threads are all busy. It also happens at the connection limit while the accept queue still has room, and whenever nginx goes through Docker's userland proxy, which accepts every connection itself. So it alone does not tell which limit was hit.

## Notes

* All retrieval, embedding and reranking logic lives in the AI backend.
* `McpToolTelemetry` times each tool call, logs it once (start, parameters, outcome, duration) and records it in the `mcp.tool.calls` metric by outcome. These logs are server-side only and go to Loki via OTLP (see "Monitoring"); no MCP logging notifications are sent to the client (#2). A failed call returns a tool result with `isError: true`: backend rejections keep their reason, other failures get a generic text, so internal details such as the backend URL stay in the log.


