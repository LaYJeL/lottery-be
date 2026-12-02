package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * A redemption option with the same unique key already exists. HTTP 409 REDEMPTION_OPTION_ALREADY_EXISTS.
 */
public class RedemptionOptionAlreadyExistsException extends ApiException {

    public RedemptionOptionAlreadyExistsException(String message) {
        super(HttpStatus.CONFLICT, "REDEMPTION_OPTION_ALREADY_EXISTS", message);
    }
}
