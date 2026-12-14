package io.jmix.ai.mcpdocs.transport;

import io.modelcontextprotocol.server.McpSyncServer;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.server.webmvc.transport.WebMvcSseServerTransportProvider;
import org.springframework.context.annotation.Bean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * The legacy SSE server is closed together with the application context.
 */
@SuppressWarnings("removal")
class SseServerHolderTest {

    @Test
    void closingTheHolderClosesTheServer() {
        McpSyncServer server = mock(McpSyncServer.class);

        new SseCompatibilityConfig.SseServerHolder(mock(WebMvcSseServerTransportProvider.class), server).close();

        verify(server).closeGracefully();
    }

    @Test
    void theBeanIsClosedWithTheContext() {
        Bean bean = java.util.Arrays.stream(SseCompatibilityConfig.class.getDeclaredMethods())
                .filter(method -> method.getName().equals("sseServerHolder"))
                .findFirst().orElseThrow()
                .getAnnotation(Bean.class);
        assertThat(bean.destroyMethod()).isEqualTo("close");
    }
}
