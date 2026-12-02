package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * Not enough available points for the operation. HTTP 400 INSUFFICIENT_POINTS.
 */
public class InsufficientPointsException extends ApiException {

    public InsufficientPointsException(String message) {
        super(HttpStatus.BAD_REQUEST, "INSUFFICIENT_POINTS", message);
    }
}
