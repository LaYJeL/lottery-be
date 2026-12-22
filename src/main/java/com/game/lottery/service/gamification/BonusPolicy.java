package com.game.lottery.service.gamification;

import com.game.lottery.config.GamificationProperties;
import com.game.lottery.config.GamificationProperties.StreakMilestone;
import com.game.lottery.config.PointsProperties;
import com.game.lottery.enums.UserLevel;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;

/**
 * The configured level and streak rules ({@code app.gamification}). Every rate it returns is the one in force: zero
 * while bonuses are switched off.
 */
@Component
@RequiredArgsConstructor
public class BonusPolicy {

    private final GamificationProperties properties;
    private final PointsProperties pointsProperties;

    /**
     * The bonus is paid out of the platform margin, so with the smallest allowed margin a reward with the full bonus
     * must still be below the payout. Otherwise the platform would pay users more than the network pays it.
     */
    @PostConstruct
    void verifyMarginCoversBonus() {
        BigDecimal largestUserShare = BigDecimal.ONE.subtract(pointsProperties.getMinMargin())
                .multiply(BigDecimal.ONE.add(properties.getMaxBonusRate()));
        if (largestUserShare.compareTo(BigDecimal.ONE) >= 0) {
            throw new IllegalStateException("app.gamification.max-bonus-rate " + properties.getMaxBonusRate()
                    + " is not covered by app.points.min-margin " + pointsProperties.getMinMargin());
        }
    }

    public UserLevel levelFor(long earnedPoints) {
        UserLevel reached = UserLevel.BRONZE;
        for (UserLevel level : UserLevel.values()) {
            if (earnedPoints >= minPoints(level)) {
                reached = level;
            }
        }
        return reached;
    }

    public long minPoints(UserLevel level) {
        return properties.getLevels().get(level).minPoints();
    }

    public BigDecimal levelRate(UserLevel level) {
        return inForce(properties.getLevels().get(level).bonusRate());
    }

    /** Bonus of the longest milestone reached with {@code streakDays}. */
    public BigDecimal streakRate(int streakDays) {
        return milestones().stream().filter(milestone -> streakDays >= milestone.days())
                .map(StreakMilestone::bonusRate).reduce(BigDecimal.ZERO, (shorter, longer) -> longer);
    }

    /** Milestones by rising length, with the rates in force. */
    public List<StreakMilestone> milestones() {
        return properties.getStreakMilestones().stream()
                .map(milestone -> new StreakMilestone(milestone.days(), inForce(milestone.bonusRate()))).toList();
    }

    public BigDecimal totalRate(UserLevel level, int streakDays) {
        return levelRate(level).add(streakRate(streakDays)).min(properties.getMaxBonusRate());
    }

    private BigDecimal inForce(BigDecimal rate) {
        return properties.isBonusesEnabled() ? rate : BigDecimal.ZERO;
    }
}
