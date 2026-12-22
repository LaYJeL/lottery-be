package com.game.lottery.controller;

import com.game.lottery.dto.gamification.GamificationSummaryDto;
import com.game.lottery.dto.gamification.GamificationSummaryDto.LevelDto;
import com.game.lottery.dto.gamification.GamificationSummaryDto.LevelTierDto;
import com.game.lottery.dto.gamification.GamificationSummaryDto.OnboardingStepsDto;
import com.game.lottery.dto.gamification.GamificationSummaryDto.StreakDto;
import com.game.lottery.dto.gamification.GamificationSummaryDto.StreakMilestoneDto;
import com.game.lottery.enums.UserLevel;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.service.gamification.GamificationOverviewService;
import com.game.lottery.service.gamification.StreakService;
import com.game.lottery.support.ControllerSliceTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ControllerSliceTest(GamificationController.class)
class GamificationControllerTest {

    @Autowired
    private MockMvc mockMvc;
    @MockBean
    private GamificationOverviewService overviewService;
    @MockBean
    private StreakService streakService;
    @MockBean
    private UserProvisioningService userProvisioningService;

    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        given(userProvisioningService.ensureUserExists(any(Jwt.class))).willReturn(userId);
        given(overviewService.getSummary(userId)).willReturn(new GamificationSummaryDto(
                new LevelDto(UserLevel.SILVER, 15000, new BigDecimal("0.03"), UserLevel.GOLD, 10000L, 50),
                List.of(new LevelTierDto(UserLevel.BRONZE, 0, BigDecimal.ZERO)),
                new StreakDto(8, 12, true, Instant.parse("2026-12-02T22:00:00Z"), new BigDecimal("0.01")),
                List.of(new StreakMilestoneDto(7, new BigDecimal("0.01"))), new BigDecimal("0.04"),
                new OnboardingStepsDto(true, false, true, true, true)));
    }

    @Test
    void summary_shouldReturnLevelStreakAndSteps_whenAuthenticated() throws Exception {
        mockMvc.perform(get("/api/v1/gamification/me").with(jwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.level.current").value("SILVER"))
                .andExpect(jsonPath("$.level.next").value("GOLD"))
                .andExpect(jsonPath("$.level.pointsToNext").value(10000))
                .andExpect(jsonPath("$.tiers[0].level").value("BRONZE"))
                .andExpect(jsonPath("$.streak.current").value(8))
                .andExpect(jsonPath("$.streak.dayEndsAt").value("2026-12-02T22:00:00Z"))
                .andExpect(jsonPath("$.streakMilestones[0].days").value(7))
                .andExpect(jsonPath("$.totalBonusRate").value(0.04))
                .andExpect(jsonPath("$.onboarding.phoneAdded").value(false));
        verifyNoInteractions(streakService);
    }

    @Test
    void checkIn_shouldCountTheDayBeforeReadingTheSummary_whenAuthenticated() throws Exception {
        mockMvc.perform(post("/api/v1/gamification/check-in").with(jwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.streak.checkedInToday").value(true));

        InOrder order = inOrder(streakService, overviewService);
        order.verify(streakService).checkIn(userId);
        order.verify(overviewService).getSummary(userId);
    }

    @Test
    void endpoints_shouldReturn401_whenNoToken() throws Exception {
        mockMvc.perform(get("/api/v1/gamification/me")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/gamification/check-in")).andExpect(status().isUnauthorized());
        verifyNoInteractions(streakService);
    }
}
