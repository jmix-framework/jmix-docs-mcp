package io.jmix.ai.mcpdocs.e2e;

import io.jmix.ai.mcpdocs.search.SearchOptions;
import io.modelcontextprotocol.client.McpSyncClient;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Guards the MCP contract the server had on MCP SDK 0.12.1, which SDK 2.x changes by default:
 * loosely typed tool arguments are accepted, and tool input schemas carry no {@code "$schema"}.
 */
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
class McpSdkCompatibilityE2ETest extends BaseE2ETest {

    private static final Map<String, Object> LOOSELY_TYPED_ARGUMENTS = Map.of(
            "queryText", "Jmix DataGrid",
            "jmixVersion", 2,        // number where the schema says string
            "maxResults", "5");      // string where the schema says integer

    @Test
    void bothTransportsAcceptLooselyTypedArguments() {
        try (McpSyncClient client = streamableClient()) {
            assertThat(search(client, LOOSELY_TYPED_ARGUMENTS).isError()).isFalse();
        }
        try (McpSyncClient client = sseClient()) {
            assertThat(search(client, LOOSELY_TYPED_ARGUMENTS).isError()).isFalse();
        }

        verify(backend, times(2)).search("Jmix DataGrid", new SearchOptions("2", 5, null));
    }

    @Test
    void bothTransportsPublishTheToolSchemaWithoutASchemaDeclaration() {
        try (McpSyncClient client = streamableClient()) {
            assertSchemaWithoutDeclaration(client.listTools().tools().getFirst().inputSchema());
        }
        try (McpSyncClient client = sseClient()) {
            assertSchemaWithoutDeclaration(client.listTools().tools().getFirst().inputSchema());
        }
    }

    private static void assertSchemaWithoutDeclaration(Map<String, Object> schema) {
        assertThat(schema).doesNotContainKey("$schema").containsEntry("type", "object");
        assertThat(schema.get("properties")).asInstanceOf(InstanceOfAssertFactories.MAP).containsKey("queryText");
        assertThat(schema.get("required")).asInstanceOf(InstanceOfAssertFactories.LIST).contains("queryText");
    }
}
