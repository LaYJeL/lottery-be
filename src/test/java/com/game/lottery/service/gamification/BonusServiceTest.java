package com.game.lottery.service.gamification;

import com.game.lottery.config.PointsProperties;
import com.game.lottery.enums.UserLevel;
import com.game.lottery.repository.ConversionRepository;
import com.game.lottery.service.gamification.StreakService.StreakState;
import com.game.lottery.support.GamificationFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

@ExtendWith(MockitoExtension.class)
class BonusServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");

    @Mock
    private ConversionRepository conversionRepository;
    @Mock
    private StreakService streakService;

    private final UUID userId = UUID.randomUUID();

    @Test
    void bonusFor_shouldCombineEarnedLevelAndActiveStreak() {
        BonusService service = new BonusService(conversionRepository, streakService,
                new BonusPolicy(GamificationFixtures.properties(), new PointsProperties()));
        given(conversionRepository.sumEarnedPoints(userId)).willReturn(25000L);
        given(streakService.state(userId, NOW)).willReturn(new StreakState(30, 41, true, NOW));

        RewardBonus bonus = service.bonusFor(userId, NOW);

        assertThat(bonus.level()).isEqualTo(UserLevel.GOLD);
        assertThat(bonus.streakDays()).isEqualTo(30);
        assertThat(bonus.rate()).isEqualByComparingTo("0.07");
    }
}
