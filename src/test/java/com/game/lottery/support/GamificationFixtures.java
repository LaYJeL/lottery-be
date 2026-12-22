package com.game.lottery.support;

import com.game.lottery.config.GamificationProperties;
import com.game.lottery.config.GamificationProperties.LevelRule;
import com.game.lottery.config.GamificationProperties.StreakMilestone;
import com.game.lottery.enums.UserLevel;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** Gamification rules for unit tests, the same as in {@code application.yml}. */
public final class GamificationFixtures {

    private GamificationFixtures() {
    }

    public static GamificationProperties properties() {
        GamificationProperties properties = new GamificationProperties();
        properties.setLevels(new EnumMap<>(Map.of(
                UserLevel.BRONZE, level(0, "0"),
                UserLevel.SILVER, level(5000, "0.03"),
                UserLevel.GOLD, level(25000, "0.05"))));
        properties.setStreakMilestones(new ArrayList<>(List.of(milestone(7, "0.01"), milestone(30, "0.02"))));
        return properties;
    }

    public static LevelRule level(long minPoints, String bonusRate) {
        return new LevelRule(minPoints, new BigDecimal(bonusRate));
    }

    public static StreakMilestone milestone(int days, String bonusRate) {
        return new StreakMilestone(days, new BigDecimal(bonusRate));
    }
}
