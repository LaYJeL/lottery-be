package com.game.lottery.dto.admin;

import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.enums.UserLevel;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Admin view of a conversion (spec 9.2), used by the review queue. {@code bonusPoints} is part of {@code rewardPoints};
 * rate, level and streak are the snapshots the bonus was computed from.
 */
public record AdminConversionDto(
        UUID id,
        String networkCode,
        UUID userId,
        UUID offerId,
        UUID clickId,
        String externalTxnId,
        String offerName,
        BigDecimal payoutAmount,
        String payoutCurrency,
        BigDecimal marginApplied,
        long rewardPoints,
        long bonusPoints,
        BigDecimal bonusRate,
        UserLevel levelAtCredit,
        Integer streakAtCredit,
        ConversionStatus status,
        int cycle,
        Instant holdUntil,
        boolean reviewRequired,
        String reviewReason,
        int releaseAttempts,
        Instant createdAt,
        Instant approvedAt,
        Instant reversedAt,
        String reversalReason,
        long clawbackPoints,
        long debtPoints) {
}
