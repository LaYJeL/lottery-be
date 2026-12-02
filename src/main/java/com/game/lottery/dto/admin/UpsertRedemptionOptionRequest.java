package com.game.lottery.dto.admin;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

/**
 * Creates or updates a redemption option (spec 9.2). Code format, price floor, face currency and the minimum
 * redemption are validated by {@code RedemptionOptionService}. On update {@code code} must equal the stored code.
 * {@code active} defaults to {@code false} and {@code sortOrder} to 0.
 */
public record UpsertRedemptionOptionRequest(
        @NotBlank String code,
        @NotBlank String title,
        String description,
        @NotNull Long pointsCost,
        @NotNull BigDecimal faceValue,
        @NotBlank String faceCurrency,
        String imageUrl,
        Boolean active,
        Integer sortOrder) {
}
