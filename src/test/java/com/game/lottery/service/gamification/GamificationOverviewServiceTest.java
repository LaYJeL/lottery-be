package com.game.lottery.service.gamification;

import com.game.lottery.config.PointsProperties;
import com.game.lottery.dto.gamification.GamificationSummaryDto;
import com.game.lottery.dto.gamification.GamificationSummaryDto.LevelDto;
import com.game.lottery.dto.gamification.GamificationSummaryDto.LevelTierDto;
import com.game.lottery.dto.gamification.GamificationSummaryDto.OnboardingStepsDto;
import com.game.lottery.enums.UserLevel;
import com.game.lottery.exception.UserNotFoundException;
import com.game.lottery.model.User;
import com.game.lottery.model.UserOnboarding;
import com.game.lottery.repository.ClickRepository;
import com.game.lottery.repository.ConversionRepository;
import com.game.lottery.repository.OfferwallIdentityRepository;
import com.game.lottery.repository.UserRepository;
import com.game.lottery.service.gamification.StreakService.StreakState;
import com.game.lottery.support.GamificationFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;

@ExtendWith(MockitoExtension.class)
class GamificationOverviewServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");
    private static final Instant DAY_END = Instant.parse("2026-12-02T22:00:00Z");

    @Mock
    private ConversionRepository conversionRepository;
    @Mock
    private ClickRepository clickRepository;
    @Mock
    private OfferwallIdentityRepository identityRepository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private StreakService streakService;

    private final UUID userId = UUID.randomUUID();
    private final UserOnboarding checklist = new UserOnboarding();
    private GamificationOverviewService service;

    @BeforeEach
    void setUp() {
        service = new GamificationOverviewService(conversionRepository, clickRepository, identityRepository,
                userRepository, streakService, new BonusPolicy(GamificationFixtures.properties(),
                new PointsProperties()), Clock.fixed(NOW, ZoneOffset.UTC));
        lenient().when(userRepository.findWithProfileAndChecklistById(userId))
                .thenReturn(Optional.of(User.builder().checklist(checklist).build()));
        lenient().when(streakService.state(userId, NOW)).thenReturn(new StreakState(0, 0, false, DAY_END));
    }

    @Test
    void getSummary_shouldShowProgressToNextLevel_whenBetweenThresholds() {
        given(conversionRepository.sumEarnedPoints(userId)).willReturn(15000L);
        given(streakService.state(userId, NOW)).willReturn(new StreakState(9, 20, true, DAY_END));

        GamificationSummaryDto summary = service.getSummary(userId);

        LevelDto level = summary.level();
        assertThat(level.current()).isEqualTo(UserLevel.SILVER);
        assertThat(level.next()).isEqualTo(UserLevel.GOLD);
        assertThat(level.pointsToNext()).isEqualTo(10000);
        assertThat(level.progressPercent()).isEqualTo(50);
        assertThat(level.bonusRate()).isEqualByComparingTo("0.03");
        assertThat(summary.streak().current()).isEqualTo(9);
        assertThat(summary.streak().bonusRate()).isEqualByComparingTo("0.01");
        assertThat(summary.streak().dayEndsAt()).isEqualTo(DAY_END);
        assertThat(summary.totalBonusRate()).isEqualByComparingTo("0.04");
        assertThat(summary.tiers()).extracting(LevelTierDto::minPoints).containsExactly(0L, 5000L, 25000L);
        assertThat(summary.streakMilestones()).hasSize(2);
    }

    @Test
    void getSummary_shouldHaveNoNextLevel_whenHighestLevelReached() {
        given(conversionRepository.sumEarnedPoints(userId)).willReturn(26000L);

        LevelDto level = service.getSummary(userId).level();

        assertThat(level.current()).isEqualTo(UserLevel.GOLD);
        assertThat(level.next()).isNull();
        assertThat(level.pointsToNext()).isNull();
        assertThat(level.progressPercent()).isEqualTo(100);
    }

    @Test
    void getSummary_shouldLeaveAllStepsOpen_whenUserIsNew() {
        assertThat(service.getSummary(userId).onboarding())
                .isEqualTo(new OnboardingStepsDto(false, false, false, false, false));
    }

    @Test
    void getSummary_shouldTickSteps_whenUserDidThem() {
        checklist.setFirstNamePresent(true);
        checklist.setLastNamePresent(true);
        checklist.setCountryPresent(true);
        checklist.setPhonePresent(true);
        given(identityRepository.existsByUserId(userId)).willReturn(true);
        given(conversionRepository.sumEarnedPoints(userId)).willReturn(700L);
        given(streakService.state(userId, NOW)).willReturn(new StreakState(0, 1, false, DAY_END));

        assertThat(service.getSummary(userId).onboarding())
                .isEqualTo(new OnboardingStepsDto(true, true, true, true, true));
    }

    @Test
    void getSummary_shouldThrowNotFound_whenUserIsMissing() {
        given(userRepository.findWithProfileAndChecklistById(userId)).willReturn(Optional.empty());
        assertThatThrownBy(() -> service.getSummary(userId)).isInstanceOf(UserNotFoundException.class);
    }
}
