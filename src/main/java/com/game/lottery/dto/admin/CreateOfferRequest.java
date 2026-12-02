package com.game.lottery.dto.admin;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Creates an offer of a GENERIC network (spec 9.2). Limits, URL rules and the maximum reward are validated by
 * {@code OfferAdminService} (400 {@code VALIDATION_FAILED}). {@code maxConversionsPerClick} defaults to 1,
 * {@code active} to {@code true} and {@code sortOrder} to 0.
 */
public record CreateOfferRequest(
        @NotNull UUID networkId,
        @NotBlank String externalId,
        @NotBlank String title,
        String description,
        String imageUrl,
        @NotBlank String trackingUrlTemplate,
        @NotNull BigDecimal payout,
        @NotNull Long rewardPoints,
        Integer maxConversionsPerClick,
        Integer maxConversionsPerUser,
        List<String> countryCodes,
        Boolean active,
        Integer sortOrder) {
}
