package com.game.lottery.config;

import com.game.lottery.enums.UserLevel;
import com.game.lottery.support.GamificationFixtures;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static com.game.lottery.support.GamificationFixtures.level;
import static com.game.lottery.support.GamificationFixtures.milestone;
import static org.assertj.core.api.Assertions.assertThat;

class GamificationPropertiesTest {

    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();

    private final GamificationProperties properties = GamificationFixtures.properties();

    @Test
    void validate_shouldPass_whenRulesAreTheDefaults() {
        assertThat(VALIDATOR.validate(properties)).isEmpty();
    }

    @Test
    void validate_shouldFail_whenLevelIsMissing() {
        properties.getLevels().remove(UserLevel.SILVER);
        assertInvalid("levelsOrdered");
    }

    @Test
    void validate_shouldFail_whenThresholdsDoNotRise() {
        properties.getLevels().put(UserLevel.GOLD, level(5000, "0.05"));
        assertInvalid("levelsOrdered");
    }

    @Test
    void validate_shouldFail_whenLowestLevelDoesNotStartAtZero() {
        properties.getLevels().put(UserLevel.BRONZE, level(1, "0"));
        assertInvalid("levelsOrdered");
    }

    @Test
    void validate_shouldFail_whenMilestonesAreNotOrdered() {
        properties.setStreakMilestones(List.of(milestone(30, "0.02"), milestone(7, "0.01")));
        assertInvalid("streakMilestonesOrdered");
    }

    @Test
    void validate_shouldFail_whenLevelBonusIsNegative() {
        properties.getLevels().put(UserLevel.GOLD, level(25000, "-0.01"));
        assertThat(VALIDATOR.validate(properties)).hasSize(1);
    }

    @Test
    void validate_shouldFail_whenBonusCapIsAboveTheAllowedMaximum() {
        properties.setMaxBonusRate(new BigDecimal("0.21"));
        assertInvalid("maxBonusRate");
    }

    private void assertInvalid(String property) {
        assertThat(VALIDATOR.validate(properties)).extracting(violation -> violation.getPropertyPath().toString())
                .containsExactly(property);
    }
}
