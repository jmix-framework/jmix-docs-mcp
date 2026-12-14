package io.jmix.ai.mcpdocs.admission;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** How charges come off the per-client and shared token budgets and their three windows. */
class TokenBudgetsTest {

    private final TokenBudgets budgets = new TokenBudgets(budgets(500, 1_000, 5_000, 500, 5_000, 50_000));

    @Test
    void aChargeComesOffEveryWindowOfBothBudgets() {
        assertThat(budgets.tryConsume("10.0.0.1", 50)).isEmpty();

        assertThat(budgets.remainingForClient("10.0.0.1")).isEqualTo(new TokenQuota(450, 950, 4_950));
        assertThat(budgets.remainingShared()).isEqualTo(new TokenQuota(450, 4_950, 49_950));
    }

    @Test
    void aRefusedChargeTakesNothing() {
        assertThat(budgets.tryConsume("10.0.0.1", 501)).isPresent();

        assertThat(budgets.remainingForClient("10.0.0.1")).isEqualTo(new TokenQuota(500, 1_000, 5_000));
        assertThat(budgets.remainingShared()).isEqualTo(new TokenQuota(500, 5_000, 50_000));
    }

    @Test
    void eachClientHasItsOwnBudget() {
        budgets.tryConsume("10.0.0.1", 10);
        budgets.tryConsume("10.0.0.2", 20);

        assertThat(budgets.remainingForClient("10.0.0.1").perMinute()).isEqualTo(490);
        assertThat(budgets.remainingForClient("10.0.0.2").perMinute()).isEqualTo(480);
        assertThat(budgets.remainingForClient("10.0.0.3").perMinute()).as("unseen client").isEqualTo(500);
    }

    @Test
    void theSharedMinuteWindowRefusesWhileTheHourAndDayHaveRoom() {
        assertThat(budgets.tryConsume("10.0.0.1", 500)).isEmpty();

        assertThat(budgets.tryConsume("10.0.0.2", 1)).map(LimitRejection::perClient).contains(false);
        assertThat(budgets.remainingShared()).isEqualTo(new TokenQuota(0, 4_500, 49_500));
    }

    @Test
    void aQuotaReadsAsItsThreeWindows() {
        assertThat(new TokenQuota(1, 2, 3)).hasToString("1/min, 2/hour, 3/day");
    }

    private static RateLimitProperties budgets(int clientMinute, int clientHour, int clientDay,
                                               int sharedMinute, int sharedHour, int sharedDay) {
        RateLimitProperties properties = new RateLimitProperties();
        properties.getTokens().getIp().setPerMinute(clientMinute);
        properties.getTokens().getIp().setPerHour(clientHour);
        properties.getTokens().getIp().setPerDay(clientDay);
        properties.getTokens().getGlobal().setPerMinute(sharedMinute);
        properties.getTokens().getGlobal().setPerHour(sharedHour);
        properties.getTokens().getGlobal().setPerDay(sharedDay);
        properties.getCache().setExpireDuration(Duration.ofHours(1));
        return properties;
    }
}
