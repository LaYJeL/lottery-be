package com.game.lottery.dto.admin;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.List;

/** Updates an offer (spec 9.2): same as create without the immutable {@code networkId} and {@code externalId}. */
public record UpdateOfferRequest(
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
