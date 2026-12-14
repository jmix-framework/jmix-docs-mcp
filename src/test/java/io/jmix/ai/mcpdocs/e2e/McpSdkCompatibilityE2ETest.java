package io.jmix.ai.mcpdocs.e2e;

import io.jmix.ai.mcpdocs.service.SearchOptions;
import io.jmix.ai.mcpdocs.util.mcp.McpResponse;
import io.jmix.ai.mcpdocs.util.mcp.McpSseTestClient;
import io.jmix.ai.mcpdocs.util.mcp.McpTestClient;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

/**
 * Guards the MCP contract the server had on MCP SDK 0.12.1, which SDK 2.x changes by default:
 * loosely typed tool arguments are accepted, and tool input schemas carry no {@code "$schema"}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "rate-limit.ip.capacity=20"
})
class McpSdkCompatibilityE2ETest extends BaseE2ETest {

    private static final Map<String, Object> LOOSELY_TYPED_ARGUMENTS = Map.of(
            "queryText", "Jmix DataGrid",
            "jmixVersion", 2,        // number where the schema says string
            "maxResults", "5");      // string where the schema says integer

    @Test
    void streamableHttpAcceptsLooselyTypedArguments() throws Exception {
        try (McpTestClient client = newTestClient()) {
            client.connect();
            McpResponse.ToolCallResponse result = client.callTool("search-jmix-docs", LOOSELY_TYPED_ARGUMENTS);

            assertThat(result.hasToolError()).as(result.getTextContent()).isFalse();
            verify(searchService).search(eq("Jmix DataGrid"), eq(new SearchOptions("2", 5, null)));
        }
    }

    @Test
    void sseAcceptsLooselyTypedArguments() throws Exception {
        try (McpSseTestClient client = newSseTestClient()) {
            client.connect();
            McpResponse.ToolCallResponse result = client.callTool("search-jmix-docs", LOOSELY_TYPED_ARGUMENTS);

            assertThat(result.hasToolError()).as(result.getTextContent()).isFalse();
            verify(searchService).search(eq("Jmix DataGrid"), eq(new SearchOptions("2", 5, null)));
        }
    }

    @Test
    void streamableHttpToolSchemaHasNoSchemaDeclaration() throws Exception {
        try (McpTestClient client = newTestClient()) {
            client.connect();
            assertSchemaWithoutDeclaration(client.listTools());
        }
    }

    @Test
    void sseToolSchemaHasNoSchemaDeclaration() throws Exception {
        try (McpSseTestClient client = newSseTestClient()) {
            client.connect();
            assertSchemaWithoutDeclaration(client.listTools());
        }
    }

    private static void assertSchemaWithoutDeclaration(McpResponse.ToolListResponse tools) {
        JsonNode schema = tools.findTool("search-jmix-docs").getInputSchema();
        assertThat(schema.has("$schema")).as(schema.toString()).isFalse();
        assertThat(schema.get("type").asString()).isEqualTo("object");
        assertThat(schema.get("properties").has("queryText")).isTrue();
        assertThat(schema.get("required").toString()).contains("queryText");
    }
}
