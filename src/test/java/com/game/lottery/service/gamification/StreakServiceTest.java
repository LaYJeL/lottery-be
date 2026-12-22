package com.game.lottery.service.gamification;

import com.game.lottery.config.GamificationProperties;
import com.game.lottery.model.UserStreak;
import com.game.lottery.repository.UserStreakRepository;
import com.game.lottery.service.gamification.StreakService.StreakState;
import com.game.lottery.support.GamificationFixtures;
import com.game.lottery.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class StreakServiceTest {

    /** 00:30 on 3 December in Kyiv (UTC+2), still 2 December in UTC. */
    private static final Instant NOW = Instant.parse("2026-12-02T22:30:00Z");
    private static final LocalDate TODAY = LocalDate.parse("2026-12-03");

    @Mock
    private UserStreakRepository streakRepository;

    private final UUID userId = UUID.randomUUID();
    private final GamificationProperties properties = GamificationFixtures.properties();
    private final MutableClock clock = new MutableClock();
    private StreakService service;

    @BeforeEach
    void setUp() {
        clock.setInstant(NOW);
        service = new StreakService(streakRepository, properties, clock);
    }

    @Test
    void checkIn_shouldUseTheCalendarDayOfTheConfiguredZone_whenUtcDayDiffers() {
        service.checkIn(userId);
        verify(streakRepository).checkIn(userId, TODAY, TODAY.minusDays(1), NOW);
    }

    @Test
    void state_shouldBeEmpty_whenUserNeverCheckedIn() {
        given(streakRepository.findById(userId)).willReturn(Optional.empty());
        assertThat(service.state(userId, NOW))
                .isEqualTo(new StreakState(0, 0, false, Instant.parse("2026-12-03T22:00:00Z")));
    }

    @Test
    void state_shouldBeActiveAndChecked_whenLastCheckInWasToday() {
        givenStreak(8, 12, TODAY);
        assertThat(service.state(userId, NOW))
                .isEqualTo(new StreakState(8, 12, true, Instant.parse("2026-12-03T22:00:00Z")));
    }

    @Test
    void state_shouldStayActive_whenTodayIsStillOpen() {
        givenStreak(8, 12, TODAY.minusDays(1));
        StreakState state = service.state(userId, NOW);
        assertThat(state.current()).isEqualTo(8);
        assertThat(state.checkedInToday()).isFalse();
    }

    @Test
    void state_shouldBeOver_whenADayWasMissed() {
        givenStreak(8, 12, TODAY.minusDays(2));
        StreakState state = service.state(userId, NOW);
        assertThat(state.current()).isZero();
        assertThat(state.longest()).isEqualTo(12);
    }

    private void givenStreak(int current, int longest, LocalDate lastCheckIn) {
        given(streakRepository.findById(userId)).willReturn(Optional.of(UserStreak.builder().userId(userId)
                .currentStreak(current).longestStreak(longest).lastCheckInOn(lastCheckIn).build()));
    }
}
