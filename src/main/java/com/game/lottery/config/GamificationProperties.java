package com.game.lottery.config;

import com.game.lottery.enums.UserLevel;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.validation.annotation.Validated;

import java.math.BigDecimal;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Levels, daily streaks and the points bonus they give ({@code app.gamification}). Invalid values stop the startup.
 */
@Getter
@Setter
@Validated
@Configuration
@ConfigurationProperties(prefix = "app.gamification")
public class GamificationProperties {

    /** Switches the bonus off for new conversions; levels and streaks are still shown. */
    private boolean bonusesEnabled = true;

    /** The zone whose midnight ends a check-in day. One zone for everyone: users have no stored time zone. */
    @NotNull
    private ZoneId zone = ZoneId.of("Europe/Kyiv");

    /** Upper limit of level bonus + streak bonus. It is paid out of the platform margin. */
    @NotNull
    @DecimalMin("0")
    @DecimalMax("0.20")
    private BigDecimal maxBonusRate = new BigDecimal("0.10");

    /** Every {@link UserLevel}, thresholds rising from 0. */
    @Valid
    private Map<UserLevel, LevelRule> levels = new EnumMap<>(UserLevel.class);

    /** Streak lengths that raise the bonus, shortest first; only the longest reached milestone counts. */
    @Valid
    private List<StreakMilestone> streakMilestones = new ArrayList<>();

    /**
     * @param minPoints points earned from conversions that reach the level
     * @param bonusRate share added to every reward, e.g. {@code 0.03} = +3%
     */
    public record LevelRule(@Min(0) long minPoints, @NotNull @DecimalMin("0") BigDecimal bonusRate) {
    }

    /**
     * @param days      consecutive check-in days
     * @param bonusRate share added to every reward on top of the level bonus
     */
    public record StreakMilestone(@Min(1) int days, @NotNull @DecimalMin("0") BigDecimal bonusRate) {
    }

    @AssertTrue(message = "levels must define every level, with thresholds rising from 0")
    public boolean isLevelsOrdered() {
        long previous = -1;
        for (UserLevel level : UserLevel.values()) {
            LevelRule rule = levels.get(level);
            if (rule == null || rule.minPoints() <= previous || (previous < 0 && rule.minPoints() != 0)) {
                return false;
            }
            previous = rule.minPoints();
        }
        return true;
    }

    @AssertTrue(message = "streak-milestones must be ordered by days, without duplicates")
    public boolean isStreakMilestonesOrdered() {
        int previous = 0;
        for (StreakMilestone milestone : streakMilestones) {
            if (milestone.days() <= previous) {
                return false;
            }
            previous = milestone.days();
        }
        return true;
    }
}
