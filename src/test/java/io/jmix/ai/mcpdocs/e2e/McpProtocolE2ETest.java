package io.jmix.ai.mcpdocs.e2e;

import io.jmix.ai.mcpdocs.search.BackendFailure;
import io.jmix.ai.mcpdocs.search.SearchOutcome;
import io.jmix.ai.mcpdocs.search.SearchOptions;
import io.jmix.ai.mcpdocs.util.mcp.McpResponse;
import io.jmix.ai.mcpdocs.util.mcp.McpSseTestClient;
import io.jmix.ai.mcpdocs.util.mcp.McpTestClient;
import io.jmix.ai.mcpdocs.util.data.MockMcpResponseProvider;
import io.jmix.ai.mcpdocs.util.mcp.SequentialMcpCaller;
import io.jmix.ai.mcpdocs.util.mcp.SequentialMcpCaller.McpCallResult;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * E2E tests for MCP protocol implementation.
 * Tests the full flow: Streamable HTTP connection -> initialize -> tools/list -> tools/call
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
@ActiveProfiles("test")
// One context for the class: the tests check the protocol, not the limits, so the limits are set high enough
// that the tests in this class cannot run into each other's usage
@TestPropertySource(properties = {
        "rate-limit.ip.capacity=1000",
        "rate-limit.ip.refill-tokens=1000",
        "rate-limit.global.capacity=1000",
        "rate-limit.global.refill-tokens=1000",
        "rate-limit.tokens.ip.per-minute=1000000",
        "rate-limit.tokens.ip.per-hour=1000000",
        "rate-limit.tokens.ip.per-day=1000000",
        "rate-limit.tokens.global.per-minute=1000000",
        "rate-limit.tokens.global.per-hour=1000000",
        "rate-limit.tokens.global.per-day=1000000"
})
class McpProtocolE2ETest extends BaseE2ETest {

    @Test
    void serverInfoCarriesTheNameAndTheBuildVersionOnBothTransports() throws Exception {
        // set by the Gradle test task from the project version, which the build also writes into serverInfo
        String buildVersion = System.getProperty("project.version");
        assertThat(buildVersion).as("project.version system property").isNotBlank();

        try (McpTestClient client = newTestClient()) {
            client.connect();
            assertThat(client.getServerInfo().path("name").asString()).isEqualTo("jmix-docs-mcp");
            assertThat(client.getServerInfo().path("version").asString()).isEqualTo(buildVersion);
        }
        try (McpSseTestClient client = newSseTestClient()) {
            client.connect();
            assertThat(client.getServerInfo().path("name").asString()).isEqualTo("jmix-docs-mcp");
            assertThat(client.getServerInfo().path("version").asString()).isEqualTo(buildVersion);
        }
    }


    @Test
    void testFullMcpProtocolFlow() throws Exception {
        McpTestClient client = newTestClient();

        try (client) {
            client.connect();
            // List available tools
            McpResponse.ToolListResponse toolsList = client.listTools();
            assertThat(toolsList.hasResult()).isTrue();
            assertThat(toolsList.getTools()).isNotEmpty();

            // Verify our tool is present
            McpResponse.Tool searchTool = toolsList.findTool("search-jmix-docs");
            assertThat(searchTool).isNotNull();
            assertThat(searchTool.hasDescription()).isTrue();
            assertThat(searchTool.getDescription()).contains("Search Jmix documentation");

            // Call the search tool
            McpResponse.ToolCallResponse result = client.callTool("search-jmix-docs",
                    Map.of("queryText", "Jmix DataGrid"));

            // Verify response structure
            assertThat(result.hasResult()).isTrue();
            assertThat(result.getContent()).isNotEmpty();
            assertThat(result.getContent().get(0).getType()).isEqualTo("text");

            // Verify the mocked response is returned
            assertThat(result.getTextContent()).contains("DataGrid");
        }
    }

    @Test
    void testOptionalSearchParametersArePassedToBackend() throws Exception {
        McpTestClient client = newTestClient();

        try (client) {
            client.connect();
            McpResponse.ToolCallResponse result = client.callTool("search-jmix-docs",
                    Map.of("queryText", "Jmix DataGrid",
                            "jmixVersion", "v2",
                            "maxResults", 5,
                            "tokens", 1000));

            assertThat(result.hasResult()).isTrue();
            assertThat(result.getTextContent()).contains("DataGrid");
            verify(searchService).search("Jmix DataGrid", new SearchOptions("v2", 5, 1000));
        }
    }

    @Test
    void testOmittedSearchParametersReachBackendAsNulls() throws Exception {
        McpTestClient client = newTestClient();

        try (client) {
            client.connect();
            McpResponse.ToolCallResponse result = client.callTool("search-jmix-docs",
                    Map.of("queryText", "Jmix DataGrid"));

            assertThat(result.hasResult()).isTrue();
            verify(searchService).search("Jmix DataGrid", new SearchOptions(null, null, null));
        }
    }

    @Test
    void testSearchOptionsAreForwardedToBackendUnvalidated() throws Exception {
        // Option validation is owned by the backend contract; the MCP server forwards values as-is
        McpTestClient client = newTestClient();

        try (client) {
            client.connect();
            McpResponse.ToolCallResponse result = client.callTool("search-jmix-docs",
                    Map.of("queryText", "Jmix DataGrid", "maxResults", 100));

            assertThat(result.hasResult()).isTrue();
            verify(searchService).search("Jmix DataGrid", new SearchOptions(null, 100, null));
        }
    }

    @Test
    void testBackendRejectionIsProxiedAsToolError() throws Exception {
        when(searchService.search(anyString(), any()))
                .thenThrow(new BackendFailure(
                        "Jmix docs backend rejected the request (HTTP 400 Bad Request): "
                                + "Unknown Jmix version: 2.8", SearchOutcome.BACKEND_REJECTED, null, null));

        McpTestClient client = newTestClient();

        try (client) {
            client.connect();
            McpResponse.ToolCallResponse result = client.callTool("search-jmix-docs",
                    Map.of("queryText", "Jmix DataGrid", "jmixVersion", "2.8"));

            assertThat(result.hasToolError()).isTrue();
            assertThat(result.getTextContent()).contains("Unknown Jmix version: 2.8");
        }
    }

    @Test
    void testInternalFailureIsReportedWithoutItsDetails() throws Exception {
        when(searchService.search(anyString(), any()))
                .thenThrow(new IllegalStateException("secret detail at SomeClass.java:42"));

        McpTestClient client = newTestClient();

        try (client) {
            client.connect();
            McpResponse.ToolCallResponse result = client.callTool("search-jmix-docs",
                    Map.of("queryText", "Jmix DataGrid"));

            assertThat(result.hasToolError()).isTrue();
            assertThat(result.getTextContent()).isEqualTo("Error: Internal error.");
        }
    }

    @Test
    void testMultipleSequentialToolCalls() throws Exception {
        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(3)
                .withQuery(i -> "Test query " + i)
                .call();

        assertThat(result.allSucceeded()).isTrue();
    }

    @Test
    void testToolCallWithDifferentArguments() throws Exception {
        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .useQueries("Entity listeners", "Security constraints", "Data model")
                .call();

        assertThat(result.allSucceeded()).isTrue();
    }

    @Test
    void testErrorHandlingWhenBackendServiceFails() throws Exception {
        when(searchService.search(anyString(), any()))
                .thenThrow(new RuntimeException("Backend service unavailable"));

        McpTestClient client = newTestClient();

        try (client) {
            client.connect();
            McpResponse.ToolCallResponse result = client.callTool("search-jmix-docs",
                    Map.of("queryText", "Test query"));

            // Error should be returned in response (not thrown)
            boolean hasError = result.hasError() ||
                    (result.hasResult() && result.getTextContent() != null &&
                            (result.getTextContent().contains("Error") ||
                                    result.getTextContent().contains("error") ||
                                    result.getTextContent().contains("Exception")));

            assertThat(hasError).as("Backend error should be returned in response").isTrue();
        }
    }

    @Test
    void testMcpInitializationHandshake() throws Exception {
        McpTestClient client = newTestClient();

        try (client) {
            client.connect();
            McpResponse.ToolListResponse toolsList = client.listTools();

            // MCP initialization should succeed
            assertThat(toolsList.hasResult()).isTrue();
            assertThat(toolsList.getTools()).isNotEmpty();
        }
    }

    @Test
    void testConnectionEstablishment() throws Exception {
        McpTestClient client = newTestClient();
        // Connection should be established without errors

        try (client) {
            client.connect();
            // Verify connection by making a request
            McpResponse.ToolListResponse toolsList = client.listTools();
            assertThat(toolsList.hasResult()).isTrue();
        }
    }

    @Test
    void testSseBackwardCompatibility() throws Exception {
        McpSseTestClient sseClient = newSseTestClient();

        try (sseClient) {
            sseClient.connect();

            McpResponse.ToolListResponse toolsList = sseClient.listTools();
            assertThat(toolsList.hasResult()).isTrue();
            assertThat(toolsList.getTools()).isNotEmpty();
            assertThat(toolsList.findTool("search-jmix-docs")).isNotNull();

            McpResponse.ToolCallResponse result = sseClient.callTool("search-jmix-docs",
                    Map.of("queryText", "Jmix DataGrid"));

            assertThat(result.hasResult()).isTrue();
            assertThat(result.getTextContent()).contains("DataGrid");
        }
    }

    @Test
    void testInvalidToolName() throws Exception {
        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .tool("non-existent-tool")
                .iterate(1)
                .withQuery(i -> "Test")
                .call();

        assertThat(result.hitError()).isTrue();
        assertThat(result.successfulCalls()).isZero();
    }

    @Test
    void testMissingRequiredArgument() throws Exception {
        McpTestClient client = newTestClient();

        try (client) {
            client.connect();
            // Call with empty arguments (missing queryText)
            McpResponse.ToolCallResponse result = client.callTool("search-jmix-docs", Map.of());

            boolean hasError = result.hasError() ||
                    (result.hasResult() && result.getTextContent() != null &&
                            result.getTextContent().contains("required"));

            assertThat(hasError).as("Missing required argument should fail").isTrue();
        }
    }

    @Test
    void testInvalidArgumentType() throws Exception {
        McpTestClient client = newTestClient();

        try (client) {
            client.connect();

            // Pass integer instead of string
            // Spring may auto-convert this, so we just verify server doesn't crash
            McpResponse.ToolCallResponse result = client.callTool("search-jmix-docs",
                    Map.of("queryText", 12345));

            // Either it works (auto-converted) or returns error - both acceptable
            assertThat(result).isNotNull();
        }
    }

    @Test
    void testEmptyToolCallArguments() throws Exception {
        McpTestClient client = newTestClient();

        try (client) {
            client.connect();
            McpResponse.ToolCallResponse result = client.callTool("search-jmix-docs", Map.of());

            boolean hasError = result.hasError() ||
                    (result.hasResult() && result.getTextContent() != null &&
                            (result.getTextContent().contains("Error") ||
                                    result.getTextContent().contains("required")));

            assertThat(hasError).as("Empty arguments should fail").isTrue();
        }
    }

    @Test
    void testVeryLargeResponseHandling() throws Exception {
        // Mock returns very large response
        String largeResponse = "Large response data: " + "x".repeat(10000);
        when(searchService.search(anyString(), any())).thenReturn(largeResponse);

        McpCallResult result = SequentialMcpCaller.of(newTestClient())
                .iterate(1)
                .withQuery(i -> "Test large response")
                .call();

        assertThat(result.allSucceeded()).isTrue();
    }

    @Test
    void testMultipleToolListRequests() throws Exception {
        McpTestClient client = newTestClient();

        try (client) {
            client.connect();
            // Only tool calls count against the rate limit, so listing twice needs no pause
            McpResponse.ToolListResponse first = client.listTools();
            McpResponse.ToolListResponse second = client.listTools();

            // Compare tool names (Tool class doesn't implement equals())
            assertThat(first.getTools()).hasSameSizeAs(second.getTools());
            assertThat(first.getTools()).isNotEmpty();
            assertThat(first.getTools().get(0).getName())
                    .isEqualTo(second.getTools().get(0).getName());
        }
    }
}
