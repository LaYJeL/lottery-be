package com.game.lottery.dto.redemption;

import java.math.BigDecimal;
import java.util.UUID;

/** An active gift card / voucher a user can redeem points for (spec 9.2). */
public record RedemptionOptionDto(
        UUID id,
        String code,
        String title,
        String description,
        long pointsCost,
        BigDecimal faceValue,
        String faceCurrency,
        String imageUrl) {
}
