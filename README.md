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
    participant Tool as MCP Server (JmixDocsTool)
    participant Admission as SearchAdmission
    participant Client as DocsBackendClient
    participant Backend as Jmix AI Backend (/api/v2/search)
    participant VS as Vector Store + Reranker

    U->>A: "How to configure Jmix security?"
    A->>Tool: callTool("search-jmix-docs", queryText [, jmixVersion, maxResults, tokens])
    Tool->>Admission: admit(clientIp, queryText): rate limits, input checks, token budgets
    Admission-->>Tool: admitted (or the rejection text, returned as an error result)
    Tool->>Client: search(queryText, options)
    Client->>Backend: POST /api/v2/search {query, jmix_version?, max_results?, tokens?}
    Backend->>VS: semantic search + rerank
    VS-->>Backend: relevance-ordered snippets (JSON)
    Backend-->>Client: JSON array
    Client-->>Tool: JSON array (or a BackendFailure with its outcome)
    Tool-->>A: tool result (snippets JSON, or isError with a text for the LLM)
    A-->>U: answer with citations/snippets
```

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

Multi-layer protection via `SearchAdmission`:
- **Per-IP rate limiting** — 300 req/hour (Bucket4j)
- **Global rate limiting** — 800 req/min (DDoS protection)
- **Token budgets** — per-IP and global limits across minute/hour/day windows
- **Input validation** — max query length 10k chars, max estimated tokens 2k

## Operations

### Configuration
`docker-compose.yml` requires `JMIX_AI_BACKEND_URL`: the Jmix AI Backend address as seen from inside the container.

### Settings
The application's own settings, with their defaults. Any of them can be set as an environment variable in Spring's form, for example `RATE_LIMIT_IP_CAPACITY=500`.

| Setting | Default | Meaning |
|---|---|---|
| `rate-limit.ip.capacity` / `refill-duration` | 300 / 1h | Requests per client IP; all come back at once every refill duration |
| `rate-limit.global.capacity` / `refill-duration` | 800 / 1m | Requests of all clients |
| `rate-limit.tokens.ip.per-minute` / `per-hour` / `per-day` | 20 000 / 100 000 / 500 000 | Estimated query tokens per client IP |
| `rate-limit.tokens.global.per-minute` / `per-hour` / `per-day` | 40 000 / 400 000 / 4 000 000 | Estimated query tokens of all clients |
| `rate-limit.input.max-query-length` / `max-estimated-input-tokens` | 10 000 / 2 000 | Largest accepted query |
| `rate-limit.cache.max-size` / `expire-duration` | 10 000 / 1h | Client IPs tracked. An IP unseen this long is forgotten and starts again with full limits, its daily token budget included |
| `mcp.server.streamable-http.session-idle-timeout` | 30m | Closes Streamable HTTP sessions with no client request; must exceed the keep-alive interval (30s) |
| `mcp.server.sse-compat.enabled` / `keep-alive-interval` | true / 30s | Legacy SSE transport |
| `mcp.watchdog.enabled` / `initial-delay` / `interval` / `timeout` / `failure-threshold` / `overload-grace` | true / 60s / 30s / 10s / 3 / 10m | Self-healing, see below |
| `jmix.ai.backend.connect-timeout` / `read-timeout` | 10s / 60s | Calls to the AI backend |

### Limits
The limits are set in `application.properties`, `docker-compose.yml` and the settings above:
- the Tomcat connection limit and thread pool;
- the heap and container memory;
- file descriptors;
- MCP session eviction.

They are sized together:
- **Connections.** An open SSE stream holds a connection and some heap, but no thread. To allow more connections, raise `server.tomcat.max-connections`, `-Xmx` and the container memory together.
- **Threads.** A tool call holds a request thread until the AI backend answers, so a slow backend uses up the threads before anything else.
- **Dead clients.** Keep-alive pings on SSE streams release the connections of clients that are gone.

### Monitoring
Actuator runs on a separate management port that is not published. It serves `/actuator/prometheus` and `/actuator/health`. Liveness and readiness are also served on the main port as `/livez` and `/readyz`. Logs can be exported over OTLP: set `management.opentelemetry.logging.export.otlp.endpoint`.

Key metrics, tagged `application="mcp-docs"`:

| Metric | Meaning |
|--------|---------|
| `tomcat_connections_current_connections`, `tomcat_threads_busy_threads` | connections and request threads in use, against their configured maximums |
| `mcp_tool_calls_seconds_count{outcome=...}` | tool calls by outcome: `success`; `backend_rejected` (400/422, the client's input); `backend_error` (other errors, redirects, or a body that is not a search result); `backend_unreachable` (refused, unknown host, timeout); `error` (a failure in this server) |
| `mcp_tool_refusals_total{reason=...}` | tool calls refused before the search: `client_request_limit`, `global_request_limit`, `invalid_query`, `client_token_budget`, `global_token_budget`. A rise in the global reasons means the server as a whole is at its limits |
| `http_client_requests_seconds_count{uri="/api/v2/search"}` | requests to the AI backend by HTTP status |
| `mcp_tcp_close_wait_connections` | sockets of the main port in CLOSE-WAIT |
| `mcp_watchdog_consecutive_failures` | failed self-probes in a row |

Example alerting rules are in [`monitoring/prometheus/mcp-docs-alerts.yml`](monitoring/prometheus/mcp-docs-alerts.yml).

### Self-healing
Docker's health check only marks a container `unhealthy`. So the application probes its own main port with a new connection on a fixed interval (`mcp.watchdog.*`). When the server stops answering, it logs the reason and a thread dump, then exits with code 2, and the container restart policy starts it again.

It does not restart an overloaded server unless that lasts a long time (`mcp.watchdog.overload-grace`): every request thread busy, which almost always means a slow AI backend, or the connection limit reached by clients that are still connected. A restart fixes neither; it would only drop every session. If the server looked overloaded on any failure of the streak, it waits; otherwise it restarts after the failure threshold, for example when more than 10% of the connections belong to clients that are gone (CLOSE-WAIT). `mcp.watchdog.overload-grace` replaces `mcp.watchdog.busy-threads-grace`, which is no longer read. A failing backend is reported by the tool-call metrics, not fixed by restarts.

### Reverse proxy
The MCP endpoints use SSE. A proxy in front of the server must:
- not buffer, cache or compress responses;
- use read timeouts above the 30s keep-alive interval and above the longest tool call;
- set `X-Forwarded-For` to the client address it sees, instead of appending to the value the client sent;
- not expose the management port, or the application port, directly. `docker-compose.yml` publishes the application port on `127.0.0.1` only, for a proxy on the same host; a proxy in another container reaches it over the Docker network.

[`deploy/nginx/docs-mcp.jmix.io.conf`](deploy/nginx/docs-mcp.jmix.io.conf) is an example nginx configuration.

### Troubleshooting
If the server stops answering, collect evidence before restarting it:
- the container's exit code and Docker events;
- the process limits and open file descriptors;
- the socket states of the main port;
- a thread dump: `SIGQUIT` to the Java process prints it to the container log.

Exit code 2 means the watchdog restarted the server; the log before it has the reason and a thread dump. Exit code 3 means the Java heap ran out.

## Notes

* All retrieval, embedding and reranking logic lives in the AI backend.
* `SearchCallRecorder` times each admitted search, logs it once (parameters, outcome, duration; not the query text) and records it in the `mcp.tool.calls` metric by outcome. Calls refused by the rate limits, input checks or token budgets are logged as warnings and counted in `mcp.tool.refusals` by reason, not timed. These logs are server-side only and go to Loki via OTLP (see "Monitoring"); no MCP logging notifications are sent to the client (#2). A failed call returns a tool result with `isError: true`: `DocsBackendClient` decides what the client may see, so backend rejections keep their reason, other failures get a generic text, and internal details such as the backend URL stay in the log.


