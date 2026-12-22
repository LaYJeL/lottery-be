package com.game.lottery.repository;

import com.game.lottery.model.UserStreak;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public interface UserStreakRepository extends JpaRepository<UserStreak, UUID> {

    /**
     * Counts the check-in of {@code today} at most once, in one statement, so parallel requests cannot count a day
     * twice: the streak grows by one after a check-in on {@code yesterday}, otherwise it starts again at 1.
     *
     * @return 1 when the day was counted, 0 when it had already been counted
     */
    @Modifying(clearAutomatically = true)
    @Query(nativeQuery = true, value = """
            INSERT INTO lottery.user_streaks AS s
                (user_id, current_streak, longest_streak, last_check_in_on, created_at, modified_at)
            VALUES (:userId, 1, 1, :today, :now, :now)
            ON CONFLICT (user_id) DO UPDATE SET
                current_streak = CASE WHEN s.last_check_in_on = :yesterday THEN s.current_streak + 1 ELSE 1 END,
                longest_streak = GREATEST(s.longest_streak,
                    CASE WHEN s.last_check_in_on = :yesterday THEN s.current_streak + 1 ELSE 1 END),
                last_check_in_on = :today,
                modified_at = :now
            WHERE s.last_check_in_on < :today
            """)
    int checkIn(@Param("userId") UUID userId, @Param("today") LocalDate today,
            @Param("yesterday") LocalDate yesterday, @Param("now") Instant now);
}
