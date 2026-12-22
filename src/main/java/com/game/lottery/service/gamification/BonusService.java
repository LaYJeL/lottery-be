package com.game.lottery.service.gamification;

import com.game.lottery.enums.UserLevel;
import com.game.lottery.repository.ConversionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/** The bonus a user's next reward gets: level reached with the points earned so far, plus the active streak. */
@Service
@RequiredArgsConstructor
public class BonusService {

    private final ConversionRepository conversionRepository;
    private final StreakService streakService;
    private final BonusPolicy bonusPolicy;

    @Transactional(readOnly = true)
    public RewardBonus bonusFor(UUID userId, Instant now) {
        UserLevel level = bonusPolicy.levelFor(conversionRepository.sumEarnedPoints(userId));
        int streakDays = streakService.state(userId, now).current();
        return new RewardBonus(level, streakDays, bonusPolicy.totalRate(level, streakDays));
    }
}
