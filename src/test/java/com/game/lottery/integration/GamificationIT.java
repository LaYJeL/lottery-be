package com.game.lottery.integration;

import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.enums.UserLevel;
import com.game.lottery.model.Conversion;
import com.game.lottery.service.gamification.GamificationOverviewService;
import com.game.lottery.service.gamification.StreakService;
import com.game.lottery.support.PostbackItSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Levels, streaks and the bonus end to end with real BitLabs postbacks: 1 USD is 700 base points. The base class checks
 * after every test that the ledger holds exactly {@code reward_points}, bonus included.
 */
class GamificationIT extends PostbackItSupport {

    private static final Instant MORNING = Instant.parse("2026-12-10T08:00:00Z");
    private static final Duration DAY = Duration.ofDays(1);

    @Autowired
    private StreakService streakService;
    @Autowired
    private GamificationOverviewService overviewService;

    @AfterEach
    void restoreNetworkMode() {
        setBitlabsMode("ACTIVE");
    }

    @Test
    void summary_shouldStartAtBronzeWithOpenSteps_whenUserIsNew() throws Exception {
        mockMvc.perform(get("/api/v1/gamification/me").with(userJwt(newUser())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.level.current").value("BRONZE"))
                .andExpect(jsonPath("$.level.next").value("SILVER"))
                .andExpect(jsonPath("$.level.pointsToNext").value(5000))
                .andExpect(jsonPath("$.tiers.length()").value(3))
                .andExpect(jsonPath("$.streak.current").value(0))
                .andExpect(jsonPath("$.totalBonusRate").value(0))
                .andExpect(jsonPath("$.onboarding.offerStarted").value(false))
                .andExpect(jsonPath("$.onboarding.rewardEarned").value(false));
    }

    @Test
    void checkIn_shouldGrowOncePerDayAndRestartAfterMissedDay() throws Exception {
        UUID userId = newUser();
        clock.setInstant(MORNING);
        checkIn(userId, 1, 1);
        clock.advance(Duration.ofHours(3));
        checkIn(userId, 1, 1);
        clock.setInstant(MORNING.plus(DAY));
        checkIn(userId, 2, 2);
        clock.setInstant(MORNING.plus(DAY.multipliedBy(3)));
        checkIn(userId, 1, 2);
    }

    @Test
    void checkIn_shouldCountOneDay_whenRequestsRunInParallel() throws Exception {
        UUID userId = newUser();
        clock.setInstant(MORNING);
        streakService.checkIn(userId);
        clock.setInstant(MORNING.plus(DAY));
        int threads = 8;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Void>> results = IntStream.range(0, threads).mapToObj(i -> pool.submit((Callable<Void>) () -> {
                start.await();
                streakService.checkIn(userId);
                return null;
            })).toList();
            start.countDown();
            for (Future<Void> result : results) {
                result.get();
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(streakService.state(userId, clock.instant()).current()).isEqualTo(2);
    }

    @Test
    void credit_shouldPayLevelBonusFromTheNextRewardOn_andReverseItWithTheReward() throws Exception {
        UUID userId = newUser();
        String first = creditUsd(userId, "8.00");
        assertThat(bitlabsConversion(first).getBonusPoints()).isZero();
        assertThat(overviewService.getSummary(userId).level().current()).isEqualTo(UserLevel.SILVER);

        String second = creditUsd(userId, "1.00");

        Conversion rewarded = bitlabsConversion(second);
        assertThat(rewarded.getRewardPoints()).isEqualTo(721);
        assertThat(rewarded.getBonusPoints()).isEqualTo(21);
        assertThat(rewarded.getLevelAtCredit()).isEqualTo(UserLevel.SILVER);
        assertThat(rewarded.getStreakAtCredit()).isZero();
        assertThat(balance(userId).pending()).isEqualTo(5600 + 721);
        mockMvc.perform(get("/api/v1/points/conversions").with(userJwt(userId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].rewardPoints").value(721))
                .andExpect(jsonPath("$.content[0].bonusPoints").value(21));

        bitlabsCallback(reconciliation("r" + second, second, "-1.00")).andExpect(status().isOk());
        assertThat(balance(userId).pending()).isEqualTo(5600);
        bitlabsCallback(reconciliation("r" + first, first, "-8.00")).andExpect(status().isOk());
        assertThat(balance(userId).pending()).isZero();
        assertThat(overviewService.getSummary(userId).level().current()).isEqualTo(UserLevel.BRONZE);
    }

    @Test
    void credit_shouldAddStreakBonus_whenMilestoneReached() throws Exception {
        UUID userId = newUser();
        for (int day = 0; day < 7; day++) {
            clock.setInstant(MORNING.plus(DAY.multipliedBy(day)));
            streakService.checkIn(userId);
        }

        Conversion conversion = bitlabsConversion(creditUsd(userId, "1.00"));

        assertThat(conversion.getBonusPoints()).isEqualTo(7);
        assertThat(conversion.getStreakAtCredit()).isEqualTo(7);
        assertThat(conversion.getLevelAtCredit()).isEqualTo(UserLevel.BRONZE);
    }

    @Test
    void review_shouldCreditWithTheBonusStoredAtCreation_whenLevelDropsBeforeTheDecision() throws Exception {
        UUID userId = newUser();
        String first = creditUsd(userId, "8.00");
        setBitlabsMode("QUARANTINE");
        Conversion held = bitlabsConversion(creditUsd(userId, "1.00"));
        setBitlabsMode("ACTIVE");
        assertThat(held.getStatus()).isEqualTo(ConversionStatus.UNDER_REVIEW);
        bitlabsCallback(reconciliation("r" + first, first, "-8.00")).andExpect(status().isOk());

        mockMvc.perform(put("/api/v1/admin/conversions/{id}/review", held.getId()).with(adminJwt(UUID.randomUUID()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"CREDIT\",\"note\":\"checked with the network\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rewardPoints").value(721))
                .andExpect(jsonPath("$.bonusPoints").value(21))
                .andExpect(jsonPath("$.levelAtCredit").value("SILVER"));
        assertThat(balance(userId).pending()).isEqualTo(721);
    }

    private void checkIn(UUID userId, int expectedCurrent, int expectedLongest) throws Exception {
        mockMvc.perform(post("/api/v1/gamification/check-in").with(userJwt(userId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.streak.current").value(expectedCurrent))
                .andExpect(jsonPath("$.streak.longest").value(expectedLongest))
                .andExpect(jsonPath("$.streak.checkedInToday").value(true))
                .andExpect(jsonPath("$.onboarding.checkedIn").value(true));
    }

    /** A signed BitLabs credit of {@code usd}; returns its reference. */
    private String creditUsd(UUID userId, String usd) throws Exception {
        String tx = uniqueTx();
        bitlabsCallback(credit(bitlabsUid(userId), tx, usd)).andExpect(status().isOk());
        return tx;
    }
}
