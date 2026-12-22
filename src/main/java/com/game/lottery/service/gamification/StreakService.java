package com.game.lottery.service.gamification;

import com.game.lottery.config.GamificationProperties;
import com.game.lottery.model.UserStreak;
import com.game.lottery.repository.UserStreakRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Daily check-in streaks. A check-in gives no points by itself, it only raises the bonus on later offer rewards, so
 * there is nothing to farm with empty accounts. Days are calendar days in {@code app.gamification.zone}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StreakService {

    private final UserStreakRepository streakRepository;
    private final GamificationProperties properties;
    private final Clock clock;

    /**
     * @param current        consecutive days up to today, or up to yesterday while today is still open
     * @param longest        best streak ever
     * @param checkedInToday whether today is already counted
     * @param dayEndsAt      when the current check-in day ends
     */
    public record StreakState(int current, int longest, boolean checkedInToday, Instant dayEndsAt) {
    }

    /** Counts today's check-in. Repeating it on the same day changes nothing. */
    @Transactional
    public void checkIn(UUID userId) {
        Instant now = clock.instant();
        LocalDate today = dayOf(now);
        if (streakRepository.checkIn(userId, today, today.minusDays(1), now) > 0) {
            log.info("Daily check-in counted userId={} day={}", userId, today);
        }
    }

    @Transactional(readOnly = true)
    public StreakState state(UUID userId, Instant now) {
        LocalDate today = dayOf(now);
        Instant dayEndsAt = today.plusDays(1).atStartOfDay(properties.getZone()).toInstant();
        return streakRepository.findById(userId)
                .map(streak -> new StreakState(activeDays(streak, today), streak.getLongestStreak(),
                        !streak.getLastCheckInOn().isBefore(today), dayEndsAt))
                .orElseGet(() -> new StreakState(0, 0, false, dayEndsAt));
    }

    private LocalDate dayOf(Instant instant) {
        return instant.atZone(properties.getZone()).toLocalDate();
    }

    /** A missed day ends the streak, although the stored row changes only with the next check-in. */
    private static int activeDays(UserStreak streak, LocalDate today) {
        return streak.getLastCheckInOn().isBefore(today.minusDays(1)) ? 0 : streak.getCurrentStreak();
    }
}
