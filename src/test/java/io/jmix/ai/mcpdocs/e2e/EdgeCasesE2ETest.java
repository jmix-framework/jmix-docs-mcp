package io.jmix.ai.mcpdocs.e2e;

import io.jmix.ai.mcpdocs.search.SearchOptions;
import io.modelcontextprotocol.client.McpSyncClient;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;

/** Queries with characters that JSON, HTML or a shell treat specially reach the backend unchanged. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
@ActiveProfiles("test")
@TestPropertySource(properties = "rate-limit.ip.capacity=100")
class EdgeCasesE2ETest extends BaseE2ETest {

    private static final List<String> QUERIES = List.of(
            "How to use @Entity annotation with <generics> & 'quotes' \"double\"?",
            "Line one\nLine two\r\n\tindented",
            "Control \u0001 and null \u0000 characters",
            "Unicode: 中文, Ελληνικά, العربية, Тест 🚀🎉",
            "<script>alert('xss')</script> https://docs.jmix.io/?q=a&b=c#frag",
            "Escapes \\n \\t \\\" \\u0041",
            "{\"query\": \"nested\", \"array\": [1, 2, 3]}",
            "C:\\Program Files\\Jmix\\studio.exe",
            "'; DROP TABLE users; --");

    @Test
    void unusualQueriesReachTheBackendUnchanged() {
        try (McpSyncClient client = streamableClient()) {
            for (String query : QUERIES) {
                assertThat(search(client, query).isError()).as(query).isFalse();
            }
        }
        for (String query : QUERIES) {
            verify(backend).search(query, new SearchOptions(null, null, null));
        }
    }
}
