package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * The user already has a pending redemption. HTTP 409 REDEMPTION_LIMIT_EXCEEDED.
 */
public class RedemptionLimitExceededException extends ApiException {

    public RedemptionLimitExceededException(String message) {
        super(HttpStatus.CONFLICT, "REDEMPTION_LIMIT_EXCEEDED", message);
    }
}
