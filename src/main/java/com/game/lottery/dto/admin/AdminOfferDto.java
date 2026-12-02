package com.game.lottery.dto.admin;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Admin view of an offer (spec 9.2). {@code maxRewardPoints} is what the network's margin allows for the payout;
 * {@code payoutCurrency} is the network's.
 */
public record AdminOfferDto(
        UUID id,
        UUID networkId,
        String networkCode,
        String externalId,
        String title,
        String description,
        String imageUrl,
        String trackingUrlTemplate,
        BigDecimal payout,
        String payoutCurrency,
        long rewardPoints,
        long maxRewardPoints,
        int maxConversionsPerClick,
        Integer maxConversionsPerUser,
        List<String> countryCodes,
        boolean active,
        int sortOrder,
        Instant createdAt,
        Instant modifiedAt) {
}
