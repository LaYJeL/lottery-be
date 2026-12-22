package com.game.lottery.service.gamification;

import com.game.lottery.config.GamificationProperties;
import com.game.lottery.config.PointsProperties;
import com.game.lottery.enums.UserLevel;
import com.game.lottery.support.GamificationFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BonusPolicyTest {

    private final GamificationProperties properties = GamificationFixtures.properties();
    private final PointsProperties pointsProperties = new PointsProperties();
    private final BonusPolicy policy = new BonusPolicy(properties, pointsProperties);

    @ParameterizedTest
    @CsvSource({ "0,BRONZE", "4999,BRONZE", "5000,SILVER", "24999,SILVER", "25000,GOLD", "9000000,GOLD" })
    void levelFor_shouldReturnHighestReachedLevel_whenPointsEarned(long points, UserLevel expected) {
        assertThat(policy.levelFor(points)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({ "0,0", "6,0", "7,0.01", "29,0.01", "30,0.02", "400,0.02" })
    void streakRate_shouldReturnLongestReachedMilestone_whenStreakActive(int days, BigDecimal expected) {
        assertThat(policy.streakRate(days)).isEqualByComparingTo(expected);
    }

    @Test
    void totalRate_shouldAddLevelAndStreak_whenBelowCap() {
        assertThat(policy.totalRate(UserLevel.SILVER, 7)).isEqualByComparingTo("0.04");
    }

    @Test
    void totalRate_shouldBeCapped_whenRulesExceedTheMaximum() {
        properties.setMaxBonusRate(new BigDecimal("0.06"));
        assertThat(policy.totalRate(UserLevel.GOLD, 30)).isEqualByComparingTo("0.06");
    }

    @Test
    void rates_shouldBeZero_whenBonusesAreSwitchedOff() {
        properties.setBonusesEnabled(false);
        assertThat(policy.levelRate(UserLevel.GOLD)).isZero();
        assertThat(policy.totalRate(UserLevel.GOLD, 30)).isZero();
        assertThat(policy.milestones()).allSatisfy(milestone -> assertThat(milestone.bonusRate()).isZero());
        assertThat(policy.levelFor(25000)).isEqualTo(UserLevel.GOLD);
    }

    @Test
    void verifyMarginCoversBonus_shouldPass_whenDefaultsAreUsed() {
        assertThatCode(policy::verifyMarginCoversBonus).doesNotThrowAnyException();
    }

    @Test
    void verifyMarginCoversBonus_shouldFail_whenBonusWouldEatTheWholeMargin() {
        pointsProperties.setMinMargin(new BigDecimal("0.05"));
        assertThatThrownBy(policy::verifyMarginCoversBonus).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("max-bonus-rate");
    }

    @ParameterizedTest
    @CsvSource({ "700,0.03,21", "50,0.03,1", "33,0.03,0", "0,0.07,0", "700,0,0", "100,0.29,29" })
    void points_shouldRoundDown_whenBonusIsApplied(long base, BigDecimal rate, long expected) {
        assertThat(RewardBonus.points(base, rate)).isEqualTo(expected);
    }
}
