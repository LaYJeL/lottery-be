package com.game.lottery.service.postback.adapter;

/**
 * One postback request as received (spec 7.1, 7.2). {@code verificationUrl} and {@code rawQuery} are never decoded
 * or re-encoded; the body is never read.
 *
 * @param networkCode     validated path segment
 * @param httpMethod      {@code GET} or {@code POST}
 * @param verificationUrl public base URL + raw request URI + {@code "?" + raw query} (if any)
 * @param rawQuery        {@code request.getQueryString()}, may be {@code null}
 * @param remoteIp        {@code request.getRemoteAddr()}
 * @param userAgent       {@code User-Agent} header, may be {@code null}
 */
public record PostbackRequest(
        String networkCode,
        String httpMethod,
        String verificationUrl,
        String rawQuery,
        String remoteIp,
        String userAgent) {
}
