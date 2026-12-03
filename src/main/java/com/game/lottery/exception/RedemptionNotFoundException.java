package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * The requested redemption does not exist (or belongs to another user). HTTP 404 REDEMPTION_NOT_FOUND.
 */
public class RedemptionNotFoundException extends ApiException {

    public RedemptionNotFoundException(String message) {
        super(HttpStatus.NOT_FOUND, "REDEMPTION_NOT_FOUND", message);
    }
}
