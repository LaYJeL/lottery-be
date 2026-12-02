package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * The requested conversion does not exist. HTTP 404 CONVERSION_NOT_FOUND.
 */
public class ConversionNotFoundException extends ApiException {

    public ConversionNotFoundException(String message) {
        super(HttpStatus.NOT_FOUND, "CONVERSION_NOT_FOUND", message);
    }
}
