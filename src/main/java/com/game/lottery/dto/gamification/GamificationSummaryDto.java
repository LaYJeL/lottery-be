package com.game.lottery.dto.gamification;

import com.game.lottery.enums.UserLevel;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * The caller's level, streak, bonus and first steps. All rates are fractions ({@code 0.03} = +3%) in force right now:
 * zero while bonuses are switched off.
 *
 * @param totalBonusRate bonus the next reward gets (level + streak, capped)
 */
public record GamificationSummaryDto(
        LevelDto level,
        List<LevelTierDto> tiers,
        StreakDto streak,
        List<StreakMilestoneDto> streakMilestones,
        BigDecimal totalBonusRate,
        OnboardingStepsDto onboarding) {

    /**
     * @param earnedPoints    points from conversions that still stand, held ones included
     * @param next            the next level, {@code null} at the highest one
     * @param pointsToNext    points missing to {@code next}, {@code null} at the highest level
     * @param progressPercent progress from the current level's threshold to the next one, 100 at the highest level
     */
    public record LevelDto(UserLevel current, long earnedPoints, BigDecimal bonusRate, UserLevel next,
            Long pointsToNext, int progressPercent) {
    }

    public record LevelTierDto(UserLevel level, long minPoints, BigDecimal bonusRate) {
    }

    /** @param dayEndsAt when the current check-in day ends (the next check-in opens, a missed day ends the streak) */
    public record StreakDto(int current, int longest, boolean checkedInToday, Instant dayEndsAt,
            BigDecimal bonusRate) {
    }

    public record StreakMilestoneDto(int days, BigDecimal bonusRate) {
    }

    /** @param offerStarted an offer was clicked or an offerwall opened */
    public record OnboardingStepsDto(boolean profileCompleted, boolean phoneAdded, boolean checkedIn,
            boolean offerStarted, boolean rewardEarned) {
    }
}
