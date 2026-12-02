package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * The access token's {@code auth_time} is missing or older than {@code app.security.reauth-max-age}.
 * HTTP 403 REAUTH_REQUIRED.
 */
public class ReauthRequiredException extends ApiException {

    public ReauthRequiredException() {
        this("Recent authentication required");
    }

    public ReauthRequiredException(String message) {
        super(HttpStatus.FORBIDDEN, "REAUTH_REQUIRED", message);
    }
}
