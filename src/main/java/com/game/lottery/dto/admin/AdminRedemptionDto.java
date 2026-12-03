package com.game.lottery.dto.admin;

import com.game.lottery.enums.RedemptionStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Admin view of a redemption (spec 9.2) = {@code RedemptionDto} + user and decision fields. {@code voucherCode} is
 * masked in lists ({@code "****" + last 4}) and only shown in full by {@code GET /admin/redemptions/{id}}.
 */
public record AdminRedemptionDto(
        UUID id,
        UUID optionId,
        String optionCode,
        String optionTitle,
        long pointsCost,
        BigDecimal faceValue,
        String faceCurrency,
        RedemptionStatus status,
        String voucherCode,
        String fulfillmentReference,
        String rejectionReason,
        Instant createdAt,
        Instant decidedAt,
        UUID userId,
        String userEmail,
        String userPhone,
        boolean phoneVerified,
        String adminNote,
        UUID decidedBy,
        AdminUserStatsDto userStats) {
}
