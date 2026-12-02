package com.game.lottery.dto.offer;

import java.util.List;
import java.util.UUID;

/** An offer as shown to users (spec 9.2); never contains the tracking URL or the payout. */
public record OfferDto(
        UUID id,
        String networkCode,
        String title,
        String description,
        String imageUrl,
        long rewardPoints,
        List<String> countryCodes) {
}
