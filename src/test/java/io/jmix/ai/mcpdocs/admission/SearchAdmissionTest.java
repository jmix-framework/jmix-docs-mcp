package io.jmix.ai.mcpdocs.admission;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** What admission tells the client, and what it charges, for each way a search can be refused or admitted. */
@ExtendWith(MockitoExtension.class)
class SearchAdmissionTest {

    private static final String IP = "203.0.113.7";

    @Mock
    private RequestLimits requestLimits;
    @Mock
    private TokenBudgets tokenBudgets;

    private SearchAdmission admission;

    @BeforeEach
    void setUp() {
        // the defaults: 10 000 characters, 2 000 estimated tokens
        admission = new SearchAdmission(requestLimits, tokenBudgets, new RateLimitProperties());
        lenient().when(requestLimits.tryConsume(anyString())).thenReturn(Optional.empty());
        lenient().when(tokenBudgets.tryConsume(anyString(), anyInt())).thenReturn(Optional.empty());
    }

    @Test
    void admitsAQueryAndChargesItsEstimatedTokens() {
        assertThat(admission.admit(IP, "a".repeat(10))).isEmpty();

        verify(requestLimits).tryConsume(IP);
        verify(tokenBudgets).tryConsume(IP, 3); // ceil(10 / 4)
    }

    @Test
    void aRequestLimitRefusalSaysWhichLimitAndWhenToRetry() {
        when(requestLimits.tryConsume(IP)).thenReturn(Optional.of(new LimitRejection(true, Duration.ofMillis(2_100))));
        assertThat(admission.admit(IP, "Jmix"))
                .contains("Rate limit exceeded (per-client limit). Retry after 3s");

        when(requestLimits.tryConsume(IP)).thenReturn(Optional.of(new LimitRejection(false, Duration.ofMillis(10))));
        assertThat(admission.admit(IP, "Jmix"))
                .as("never tells the client to retry at once").contains("Rate limit exceeded (global limit). Retry after 1s");

        verifyNoInteractions(tokenBudgets);
    }

    @Test
    void anInvalidQueryCountsAsARequestButSpendsNoTokens() {
        assertThat(admission.admit(IP, null)).contains("Validation error: Query text cannot be null or blank");
        assertThat(admission.admit(IP, "   ")).contains("Validation error: Query text cannot be null or blank");
        assertThat(admission.admit(IP, "a".repeat(10_001)))
                .contains("Validation error: Query text exceeds maximum length of 10000 characters (got 10001)");

        verify(requestLimits, times(3)).tryConsume(IP);
        verifyNoInteractions(tokenBudgets);
    }

    @Test
    void theTokenEstimateHasItsOwnCeilingBelowTheLengthLimit() {
        // 8 004 characters fit the length limit but are 2 001 estimated tokens
        assertThat(admission.admit(IP, "a".repeat(8_004)))
                .contains("Validation error: Estimated input tokens (2001) exceeds maximum of 2000");
        assertThat(admission.admit(IP, "a".repeat(8_000))).isEmpty();

        verify(tokenBudgets, never()).tryConsume(IP, 2001);
        verify(tokenBudgets).tryConsume(IP, 2000);
    }

    @Test
    void aBudgetRefusalShowsWhatIsLeftOfTheRefusingBudget() {
        when(tokenBudgets.tryConsume(IP, 1)).thenReturn(Optional.of(new LimitRejection(true, Duration.ofSeconds(5))));
        when(tokenBudgets.remainingForClient(IP)).thenReturn(new TokenQuota(0, 10, 20));
        assertThat(admission.admit(IP, "Jmix"))
                .contains("Token budget exceeded for IP " + IP + ". Remaining: 0/min, 10/hour, 20/day");

        when(tokenBudgets.tryConsume(IP, 1)).thenReturn(Optional.of(new LimitRejection(false, Duration.ofSeconds(5))));
        when(tokenBudgets.remainingShared()).thenReturn(new TokenQuota(0, 300, 4_000));
        assertThat(admission.admit(IP, "Jmix"))
                .contains("Global token budget exceeded. Remaining: 0/min, 300/hour, 4000/day");
    }
}
