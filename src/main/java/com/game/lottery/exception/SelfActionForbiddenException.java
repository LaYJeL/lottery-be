package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * An admin attempted to decide on their own redemption, conversion or account. HTTP 403 SELF_ACTION_FORBIDDEN.
 */
public class SelfActionForbiddenException extends ApiException {

    public SelfActionForbiddenException(String message) {
        super(HttpStatus.FORBIDDEN, "SELF_ACTION_FORBIDDEN", message);
    }
}
