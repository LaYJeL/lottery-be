package com.game.lottery.service.offer;

import com.game.lottery.model.Offer;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** Audit snapshot of an offer (spec 5.8): payout, reward, caps and exposure settings. */
public record OfferAuditSnapshot(
        UUID networkId,
        String externalId,
        String title,
        String trackingUrlTemplate,
        BigDecimal payout,
        long rewardPoints,
        int maxConversionsPerClick,
        Integer maxConversionsPerUser,
        List<String> countryCodes,
        boolean active,
        int sortOrder) {

    public static OfferAuditSnapshot of(Offer offer) {
        return new OfferAuditSnapshot(offer.getNetwork().getId(), offer.getExternalId(), offer.getTitle(),
                offer.getTrackingUrlTemplate(), offer.getPayout(), offer.getRewardPoints(),
                offer.getMaxConversionsPerClick(), offer.getMaxConversionsPerUser(),
                List.copyOf(offer.getCountryCodes()), offer.isActive(), offer.getSortOrder());
    }
}
