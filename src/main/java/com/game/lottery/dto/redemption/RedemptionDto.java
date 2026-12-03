package com.game.lottery.dto.redemption;

import com.game.lottery.enums.RedemptionStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * A redemption request of the caller (spec 9.2). Price fields are the snapshot taken at creation.
 * {@code voucherCode} and {@code fulfillmentReference} are non-null only when {@code APPROVED};
 * {@code rejectionReason} only when {@code REJECTED}.
 */
public record RedemptionDto(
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
        Instant decidedAt) {
}
