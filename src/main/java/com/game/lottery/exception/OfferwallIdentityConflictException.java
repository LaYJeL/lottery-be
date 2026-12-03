package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * No offerwall identity could be created because every generated uid collided with an existing one (spec 7.4, retry
 * once). The request can simply be retried. HTTP 409 CONCURRENT_UPDATE.
 */
public class OfferwallIdentityConflictException extends ApiException {

    public OfferwallIdentityConflictException(String message) {
        super(HttpStatus.CONFLICT, "CONCURRENT_UPDATE", message);
    }
}
