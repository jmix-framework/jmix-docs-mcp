package io.jmix.ai.mcpdocs.search;

import io.jmix.ai.mcpdocs.admission.ClientIpResolver;
import io.jmix.ai.mcpdocs.admission.SearchAdmission;
import io.micrometer.core.instrument.Timer;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * The MCP tool: admits the call, searches the backend and turns the result or the failure into the tool result.
 * Failures reach the client as results with {@code isError: true} and a text written for its LLM.
 */
@Component
public class JmixDocsTool {

    public static final String NAME = "search-jmix-docs";

    private static final String INTERNAL_ERROR_MESSAGE = "Internal error.";

    private final ClientIpResolver clientIp;
    private final SearchAdmission admission;
    private final DocsBackendClient backend;
    private final SearchCallRecorder recorder;

    public JmixDocsTool(ClientIpResolver clientIp, SearchAdmission admission, DocsBackendClient backend,
                        SearchCallRecorder recorder) {
        this.clientIp = clientIp;
        this.admission = admission;
        this.backend = backend;
        this.recorder = recorder;
    }

    @McpTool(name = NAME, description = """
            Search Jmix documentation using semantic search with reranking. \
            Returns relevance-ordered snippets with title, source URL and content.""")
    public McpSchema.CallToolResult search(
            @McpToolParam(description = "Search query for Jmix documentation")
            String queryText,
            @McpToolParam(description = "Jmix major version to search: 'v2' or 'v3'. Omit to search the current Jmix release.",
                    required = false)
            String jmixVersion,
            @McpToolParam(description = "Maximum total number of returned snippets, 1-50. Omit for the server default.",
                    required = false)
            Integer maxResults,
            @McpToolParam(description = """
                    Approximate response token budget, 1-100000; the most relevant snippets are kept. \
                    Omit to return the full result set.""", required = false)
            Integer tokens
    ) {
        Optional<String> rejection = admission.admit(clientIp.currentClientIp(), queryText);
        if (rejection.isPresent()) {
            return error(rejection.get());
        }

        SearchOptions options = new SearchOptions(jmixVersion, maxResults, tokens);
        Timer.Sample sample = recorder.start();
        try {
            String snippets = backend.search(queryText, options);
            recorder.record(sample, SearchOutcome.SUCCESS, options, null);
            return McpSchema.CallToolResult.builder().addTextContent(snippets).build();
        } catch (BackendFailure failure) {
            recorder.record(sample, failure.outcome(), options, failure);
            return error("Error: " + failure.getMessage());
        } catch (RuntimeException e) {
            recorder.record(sample, SearchOutcome.ERROR, options, e);
            return error("Error: " + INTERNAL_ERROR_MESSAGE);
        } catch (Error e) {
            recorder.record(sample, SearchOutcome.ERROR, options, e);
            throw e;
        }
    }

    private static McpSchema.CallToolResult error(String text) {
        return McpSchema.CallToolResult.builder().addTextContent(text).isError(true).build();
    }
}
