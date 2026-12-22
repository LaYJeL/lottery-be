package com.game.lottery.dto.points;

import com.game.lottery.enums.ConversionStatus;

import java.time.Instant;
import java.util.UUID;

/**
 * One of the caller's conversions (spec 9.2). No payout and no margin. {@code offerTitle} is the linked offer's title,
 * else the stored offer name ({@code null} for BitLabs). {@code underReview} is {@code true} when the status is
 * {@code UNDER_REVIEW} or the conversion is frozen for review. {@code bonusPoints} is the level and streak bonus already
 * included in {@code rewardPoints}.
 */
public record ConversionDto(
        UUID id,
        String networkCode,
        String networkName,
        String offerTitle,
        long rewardPoints,
        long bonusPoints,
        ConversionStatus status,
        boolean underReview,
        Instant holdUntil,
        Instant createdAt,
        Instant approvedAt,
        Instant reversedAt) {
}
