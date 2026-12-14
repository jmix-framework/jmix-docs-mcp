package io.jmix.ai.mcpdocs.e2e;

import io.jmix.ai.mcpdocs.search.BackendFailure;
import io.jmix.ai.mcpdocs.search.SearchOptions;
import io.jmix.ai.mcpdocs.search.SearchOutcome;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The MCP contract of the server, through the SDK's clients for both transports. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
@ActiveProfiles("test")
// One context for the class: the tests check the protocol, not the limits, so the limits are set high enough
// that the tests in this class cannot run into each other's usage
@TestPropertySource(properties = {
        "rate-limit.ip.capacity=1000",
        "rate-limit.global.capacity=1000",
        "rate-limit.tokens.ip.per-minute=1000000",
        "rate-limit.tokens.ip.per-hour=1000000",
        "rate-limit.tokens.ip.per-day=1000000",
        "rate-limit.tokens.global.per-minute=1000000",
        "rate-limit.tokens.global.per-hour=1000000",
        "rate-limit.tokens.global.per-day=1000000"
})
class McpProtocolE2ETest extends BaseE2ETest {

    @Test
    void serverInfoCarriesTheNameAndTheBuildVersionOnBothTransports() {
        // set by the Gradle test task from the project version, which the build also writes into serverInfo
        String buildVersion = System.getProperty("project.version");
        assertThat(buildVersion).as("project.version system property").isNotBlank();

        try (McpSyncClient client = streamableClient()) {
            assertThat(client.getServerInfo().name()).isEqualTo("jmix-docs-mcp");
            assertThat(client.getServerInfo().version()).isEqualTo(buildVersion);
        }
        try (McpSyncClient client = sseClient()) {
            assertThat(client.getServerInfo().name()).isEqualTo("jmix-docs-mcp");
            assertThat(client.getServerInfo().version()).isEqualTo(buildVersion);
        }
    }

    @Test
    void bothTransportsListTheToolAndReturnTheBackendSnippets() {
        try (McpSyncClient client = streamableClient()) {
            assertThat(client.listTools().tools()).singleElement().satisfies(tool -> {
                assertThat(tool.name()).isEqualTo(TOOL);
                assertThat(tool.description()).startsWith("Search Jmix documentation");
            });
            assertThat(text(search(client, "Jmix DataGrid"))).isEqualTo(SEARCH_RESULT);
        }
        try (McpSyncClient client = sseClient()) {
            assertThat(client.listTools().tools()).extracting(McpSchema.Tool::name).containsExactly(TOOL);
            assertThat(text(search(client, "Jmix DataGrid"))).isEqualTo(SEARCH_RESULT);
        }
    }

    @Test
    void searchOptionsReachTheBackendAsGivenAndOmittedOnesAsNulls() {
        try (McpSyncClient client = streamableClient()) {
            search(client, Map.of("queryText", "Jmix DataGrid", "jmixVersion", "v2", "maxResults", 5, "tokens", 1000));
            search(client, "Entity listeners");
            // not checked here: the backend owns the contract (1-50) and rejects with a reason
            search(client, Map.of("queryText", "Data model", "maxResults", 100));
        }

        verify(backend).search("Jmix DataGrid", new SearchOptions("v2", 5, 1000));
        verify(backend).search("Entity listeners", new SearchOptions(null, null, null));
        verify(backend).search("Data model", new SearchOptions(null, 100, null));
    }

    @Test
    void aBackendRejectionReachesTheClientWithItsReason() {
        when(backend.search(anyString(), any())).thenThrow(new BackendFailure(
                "Jmix docs backend rejected the request (HTTP 400 Bad Request): Unknown Jmix version: 2.8",
                SearchOutcome.BACKEND_REJECTED, null, null));

        try (McpSyncClient client = streamableClient()) {
            McpSchema.CallToolResult result = search(client, Map.of("queryText", "Jmix DataGrid", "jmixVersion", "2.8"));

            assertThat(result.isError()).isTrue();
            assertThat(text(result)).isEqualTo(
                    "Error: Jmix docs backend rejected the request (HTTP 400 Bad Request): Unknown Jmix version: 2.8");
        }
    }

    @Test
    void anInternalFailureIsReportedWithoutItsDetails() {
        when(backend.search(anyString(), any())).thenThrow(new IllegalStateException("secret detail at SomeClass.java:42"));

        try (McpSyncClient client = streamableClient()) {
            McpSchema.CallToolResult result = search(client, "Jmix DataGrid");

            assertThat(result.isError()).isTrue();
            assertThat(text(result)).isEqualTo("Error: Internal error.");
        }
    }

    @Test
    void aMissingQueryIsRefusedByTheServer() {
        try (McpSyncClient client = streamableClient()) {
            McpSchema.CallToolResult result = search(client, Map.of());

            assertThat(result.isError()).isTrue();
            assertThat(text(result)).isEqualTo("Validation error: Query text cannot be null or blank");
        }
    }

    @Test
    void anUnknownToolIsAProtocolError() {
        try (McpSyncClient client = streamableClient()) {
            assertThatThrownBy(() -> client.callTool(new McpSchema.CallToolRequest("non-existent-tool", Map.of())))
                    .isInstanceOf(McpError.class)
                    .hasMessageContaining("Unknown tool");
        }
    }

    @Test
    void aLargeResultIsPassedOnUnchanged() {
        String large = "[{\"content\":\"" + "x".repeat(100_000) + "\"}]";
        when(backend.search(anyString(), any())).thenReturn(large);

        try (McpSyncClient client = streamableClient()) {
            assertThat(text(search(client, "Jmix DataGrid"))).isEqualTo(large);
        }
    }
}
