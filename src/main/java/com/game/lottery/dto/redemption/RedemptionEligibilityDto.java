package com.game.lottery.dto.redemption;

import com.game.lottery.enums.RedemptionBlockReason;

import java.time.Instant;
import java.util.List;

/**
 * Whether the caller may redeem now (spec 8.2 step 4, 9.2), evaluated without locks. Per-option affordability is
 * checked by the client. {@code eligibleFrom} is set only for {@code ACCOUNT_TOO_NEW}.
 */
public record RedemptionEligibilityDto(
        boolean eligible,
        List<RedemptionBlockReason> reasons,
        Instant eligibleFrom,
        long remainingDailyPoints,
        long remainingWeeklyPoints,
        long minRedemptionPoints) {
}
