package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * The redemption is below the configured minimum. HTTP 400 BELOW_MIN_REDEMPTION.
 */
public class BelowMinRedemptionException extends ApiException {

    public BelowMinRedemptionException(String message) {
        super(HttpStatus.BAD_REQUEST, "BELOW_MIN_REDEMPTION", message);
    }
}
