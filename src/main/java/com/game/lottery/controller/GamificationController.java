package com.game.lottery.controller;

import com.game.lottery.dto.gamification.GamificationSummaryDto;
import com.game.lottery.security.CurrentUser;
import com.game.lottery.security.ratelimit.RateLimited;
import com.game.lottery.service.gamification.GamificationOverviewService;
import com.game.lottery.service.gamification.StreakService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** The caller's level, daily streak and bonus. */
@RestController
@RequestMapping("/api/v1/gamification")
@RequiredArgsConstructor
public class GamificationController {

    private final GamificationOverviewService overviewService;
    private final StreakService streakService;

    @RateLimited("read")
    @GetMapping("/me")
    public GamificationSummaryDto summary() {
        return overviewService.getSummary(CurrentUser.get());
    }

    /**
     * Counts today's check-in and returns the updated summary. Idempotent per day without {@code X-Idempotency-Key}: the
     * day itself is the key.
     */
    @RateLimited("check-in")
    @PostMapping("/check-in")
    public GamificationSummaryDto checkIn() {
        UUID userId = CurrentUser.get();
        streakService.checkIn(userId);
        return overviewService.getSummary(userId);
    }
}
