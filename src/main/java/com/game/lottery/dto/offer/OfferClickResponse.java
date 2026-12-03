package com.game.lottery.dto.offer;

import java.util.UUID;

/** A recorded click and the tracking URL with {@code {click_id}} substituted (spec 9.2). */
public record OfferClickResponse(UUID clickId, String redirectUrl) {
}
