package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * A query parameter is malformed or a sort property is not whitelisted. HTTP 400 INVALID_PARAMETER.
 */
public class InvalidParameterException extends ApiException {

    public InvalidParameterException(String message) {
        super(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", message);
    }
}
