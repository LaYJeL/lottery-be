package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * The redemption is not in a state that allows the requested action. HTTP 409 INVALID_REDEMPTION_STATE.
 */
public class InvalidRedemptionStateException extends ApiException {

    public InvalidRedemptionStateException(String message) {
        super(HttpStatus.CONFLICT, "INVALID_REDEMPTION_STATE", message);
    }
}
