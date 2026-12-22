package com.game.lottery.service.gamification;

import com.game.lottery.enums.UserLevel;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * The bonus a user gets on a reward at one moment, with what it was derived from (stored on the conversion for audit).
 *
 * @param level      the user's level
 * @param streakDays the user's active check-in streak
 * @param rate       level bonus + streak bonus, capped; zero while bonuses are switched off
 */
public record RewardBonus(UserLevel level, int streakDays, BigDecimal rate) {

    /** Bonus points on top of {@code basePoints}, rounded down like every reward. */
    public long pointsOn(long basePoints) {
        return points(basePoints, rate);
    }

    public static long points(long basePoints, BigDecimal rate) {
        return BigDecimal.valueOf(basePoints).multiply(rate).setScale(0, RoundingMode.FLOOR).longValueExact();
    }
}
