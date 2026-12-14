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
    participant Telemetry as McpToolTelemetry + TimedExecutor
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
| Connections | 8192 | `server.tomcat.max-connections` | every open connection, including each open SSE stream |
| Accept queue | 100 | `server.tomcat.accept-count` | connections waiting while Tomcat is at its connection limit |
| Request threads | 200 | `server.tomcat.threads.max` | each running request; a tool call holds one until the backend answers |
| File descriptors | 65536 | `ulimits.nofile` in `docker-compose.yml` | one per connection, plus jars and backend sockets |
| Heap / container memory | 512m / 1g | `JAVA_OPTS` / `mem_limit` | measured peak RSS 653 MB with 2000 SSE streams, 11000 sessions and 250 concurrent tool calls |
| MCP sessions | 100 000 | MCP SDK default | Streamable HTTP sessions; idle ones are closed after `mcp.server.streamable-http.session-idle-timeout` (30m) |

Open SSE streams hold no thread, and keep-alive pings (30s) release the connections of clients that are gone.

The thread budget is the weak spot. A tool call holds a thread for up to 70s if the backend does not answer (`jmix.ai.backend.connect-timeout` 10s + `read-timeout` 60s). So a hung backend uses up all 200 threads at about 3 calls/s, below the global rate limit of about 13 calls/s. Every other request then waits, including health checks.

## Incident runbook

When the server stops answering (504 from nginx, failing health checks), collect this **before restarting**. Run it on the Docker host. The image has a JRE only, so there is no `jstack` or `jcmd`; the thread dump goes to the container log.

```bash
C=jmix-mcp-docs
PID=$(docker inspect -f '{{.State.Pid}}' $C)
OUT=/tmp/mcp-docs-incident-$(date +%Y%m%d-%H%M%S); mkdir -p $OUT

sudo cat /proc/$PID/limits > $OUT/limits.txt                       # Max open files
sudo ls /proc/$PID/fd | wc -l > $OUT/open-fds.txt
sudo nsenter -t $PID -n ss -s > $OUT/ss-summary.txt
sudo nsenter -t $PID -n ss -ltn '( sport = :8080 )' > $OUT/listen.txt  # Recv-Q = accept queue now, Send-Q = its size
sudo nsenter -t $PID -n ss -tn state close-wait '( sport = :8080 )' > $OUT/close-wait.txt
sudo nsenter -t $PID -n ss -tn state established '( sport = :8080 )' > $OUT/established.txt
docker stats --no-stream $C > $OUT/stats.txt
docker inspect -f 'OOMKilled={{.State.OOMKilled}} Restarts={{.RestartCount}}' $C > $OUT/state.txt
docker kill --signal=QUIT $C && sleep 2 && docker logs --since 2m $C > $OUT/thread-dump.log 2>&1
```

Then restart (`docker restart jmix-mcp-docs`) and read what was collected:

| Symptom | Limit hit |
|---------|-----------|
| `close-wait.txt` has thousands of lines; `listen.txt` shows Recv-Q at its Send-Q (100) | connections: streams of clients that are gone were not released |
| `open-fds.txt` is close to "Max open files" in `limits.txt` | file descriptors |
| `thread-dump.log` has about 200 `http-nio-8080-exec` threads waiting for the backend (`NioSocketImpl.timedRead` under `RestClient`) | request threads: the backend is slow or hung |
| `state.txt` shows `OOMKilled=true`, or `stats.txt` shows memory at the limit | memory |

The nginx error log helps too: `upstream timed out ... while connecting` means the server is not accepting connections (connection limit or file descriptors). `... while reading response header` means it accepted the connection but did not answer (request threads).

## Notes

* All retrieval, embedding and reranking logic lives in the AI backend.
* `McpToolTelemetry` + `TimedExecutor` add timing, structured logging and MCP logging notifications around tool calls.


