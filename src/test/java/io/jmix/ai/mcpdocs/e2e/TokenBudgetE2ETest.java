package io.jmix.ai.mcpdocs.e2e;

import io.jmix.ai.mcpdocs.admission.LimitRejection;
import io.jmix.ai.mcpdocs.admission.TokenBudgets;
import io.jmix.ai.mcpdocs.admission.TokenQuota;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/** Token budgets on real HTTP calls: what is charged, and what the client sees when a budget refuses. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@ActiveProfiles("test")
class TokenBudgetE2ETest extends BaseE2ETest {

    @MockitoSpyBean
    private TokenBudgets tokenBudgets;

    @Test
    void onlyTheToolCallIsChargedWithItsEstimate() {
        try (McpSyncClient client = streamableClient()) {
            client.listTools();
            search(client, "a".repeat(200));
        }

        // 200 characters are 50 estimated tokens; initialize and tools/list are free
        verify(tokenBudgets).tryConsume("127.0.0.1", 50);
        verifyNoMoreInteractions(tokenBudgets);
    }

    @Test
    void aRefusingBudgetReachesTheClientWithWhatIsLeft() {
        doReturn(Optional.of(new LimitRejection(true, Duration.ofSeconds(5)))).when(tokenBudgets).tryConsume(anyString(), anyInt());
        doReturn(new TokenQuota(0, 300, 4_000)).when(tokenBudgets).remainingForClient("127.0.0.1");

        try (McpSyncClient client = streamableClient()) {
            McpSchema.CallToolResult refused = search(client, "Jmix DataGrid");

            assertThat(refused.isError()).isTrue();
            assertThat(text(refused)).isEqualTo("Token budget exceeded for IP 127.0.0.1. Remaining: 0/min, 300/hour, 4000/day");
        }
    }
}
