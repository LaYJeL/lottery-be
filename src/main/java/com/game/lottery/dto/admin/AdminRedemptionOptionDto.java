package com.game.lottery.dto.admin;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Admin view of a redemption option (spec 9.2): the user fields plus exposure, the face-value price floor
 * {@code minPointsCost} and the implied rate {@code pointsCost / faceValue}.
 */
public record AdminRedemptionOptionDto(
        UUID id,
        String code,
        String title,
        String description,
        long pointsCost,
        BigDecimal faceValue,
        String faceCurrency,
        String imageUrl,
        boolean active,
        int sortOrder,
        long minPointsCost,
        BigDecimal impliedPointsPerUnit,
        Instant createdAt,
        Instant modifiedAt) {
}
