package com.game.lottery.service.gamification;

import com.game.lottery.dto.gamification.GamificationSummaryDto;
import com.game.lottery.dto.gamification.GamificationSummaryDto.LevelDto;
import com.game.lottery.dto.gamification.GamificationSummaryDto.LevelTierDto;
import com.game.lottery.dto.gamification.GamificationSummaryDto.OnboardingStepsDto;
import com.game.lottery.dto.gamification.GamificationSummaryDto.StreakDto;
import com.game.lottery.dto.gamification.GamificationSummaryDto.StreakMilestoneDto;
import com.game.lottery.enums.UserLevel;
import com.game.lottery.exception.UserNotFoundException;
import com.game.lottery.model.UserOnboarding;
import com.game.lottery.repository.ClickRepository;
import com.game.lottery.repository.ConversionRepository;
import com.game.lottery.repository.OfferwallIdentityRepository;
import com.game.lottery.repository.UserRepository;
import com.game.lottery.service.gamification.StreakService.StreakState;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.Arrays;
import java.util.UUID;

/** Read side of levels, streaks and first steps for the user API. */
@Service
@RequiredArgsConstructor
public class GamificationOverviewService {

    private static final int FULL_PROGRESS = 100;

    private final ConversionRepository conversionRepository;
    private final ClickRepository clickRepository;
    private final OfferwallIdentityRepository identityRepository;
    private final UserRepository userRepository;
    private final StreakService streakService;
    private final BonusPolicy bonusPolicy;
    private final Clock clock;

    @Transactional(readOnly = true)
    public GamificationSummaryDto getSummary(UUID userId) {
        long earnedPoints = conversionRepository.sumEarnedPoints(userId);
        UserLevel level = bonusPolicy.levelFor(earnedPoints);
        StreakState streak = streakService.state(userId, clock.instant());
        return new GamificationSummaryDto(
                levelDto(level, earnedPoints),
                Arrays.stream(UserLevel.values()).map(tier -> new LevelTierDto(tier, bonusPolicy.minPoints(tier),
                        bonusPolicy.levelRate(tier))).toList(),
                new StreakDto(streak.current(), streak.longest(), streak.checkedInToday(), streak.dayEndsAt(),
                        bonusPolicy.streakRate(streak.current())),
                bonusPolicy.milestones().stream().map(milestone -> new StreakMilestoneDto(milestone.days(),
                        milestone.bonusRate())).toList(),
                bonusPolicy.totalRate(level, streak.current()),
                onboarding(userId, earnedPoints, streak));
    }

    private LevelDto levelDto(UserLevel level, long earnedPoints) {
        boolean highest = level.ordinal() == UserLevel.values().length - 1;
        if (highest) {
            return new LevelDto(level, earnedPoints, bonusPolicy.levelRate(level), null, null, FULL_PROGRESS);
        }
        UserLevel next = UserLevel.values()[level.ordinal() + 1];
        long from = bonusPolicy.minPoints(level);
        long to = bonusPolicy.minPoints(next);
        int percent = (int) ((earnedPoints - from) * FULL_PROGRESS / (to - from));
        return new LevelDto(level, earnedPoints, bonusPolicy.levelRate(level), next, to - earnedPoints, percent);
    }

    private OnboardingStepsDto onboarding(UUID userId, long earnedPoints, StreakState streak) {
        UserOnboarding checklist = userRepository.findWithProfileAndChecklistById(userId)
                .orElseThrow(() -> new UserNotFoundException("User not found: " + userId)).getChecklist();
        return new OnboardingStepsDto(
                checklist.isFirstNamePresent() && checklist.isLastNamePresent() && checklist.isCountryPresent(),
                checklist.isPhonePresent(),
                streak.longest() > 0,
                clickRepository.existsByUserId(userId) || identityRepository.existsByUserId(userId),
                earnedPoints > 0);
    }
}
