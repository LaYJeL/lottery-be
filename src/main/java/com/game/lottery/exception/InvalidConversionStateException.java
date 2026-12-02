package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * The conversion is not in a state that allows the requested action. HTTP 409 INVALID_CONVERSION_STATE.
 */
public class InvalidConversionStateException extends ApiException {

    public InvalidConversionStateException(String message) {
        super(HttpStatus.CONFLICT, "INVALID_CONVERSION_STATE", message);
    }
}
