package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * The user is no longer eligible (blocked, phone unverified, ...) for the admin action. HTTP 409 USER_NOT_ELIGIBLE.
 */
public class UserNotEligibleException extends ApiException {

    public UserNotEligibleException(String message) {
        super(HttpStatus.CONFLICT, "USER_NOT_ELIGIBLE", message);
    }
}
