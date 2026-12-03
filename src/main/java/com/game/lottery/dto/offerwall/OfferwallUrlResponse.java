package com.game.lottery.dto.offerwall;

/** Per-user offerwall iframe URL (spec 9.2, 7.4); contains the user's pseudonymous uid, never the user id. */
public record OfferwallUrlResponse(String provider, String url) {
}
