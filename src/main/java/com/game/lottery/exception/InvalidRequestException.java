package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * Cross-field or business validation failed (network config, offer limits, option price floor, margin/hold bounds, phone normalization, ...). HTTP 400 VALIDATION_FAILED.
 */
public class InvalidRequestException extends ApiException {

    public InvalidRequestException(String message) {
        super(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
    }
}
