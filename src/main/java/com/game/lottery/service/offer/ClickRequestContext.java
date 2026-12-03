package com.game.lottery.service.offer;

/**
 * Request data a click needs (spec 9.2).
 *
 * @param remoteIp         {@code request.getRemoteAddr()} (TCP peer unless proxies are configured, spec 4.3)
 * @param userAgent        nullable
 * @param geoCountryHeader value of {@code app.clicks.geo-country-header}; {@code null} when not configured/absent
 */
public record ClickRequestContext(String remoteIp, String userAgent, String geoCountryHeader) {
}
