package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * The offerwall provider is disabled or not configured. HTTP 404 OFFERWALL_UNAVAILABLE.
 */
public class OfferwallUnavailableException extends ApiException {

    public OfferwallUnavailableException(String message) {
        super(HttpStatus.NOT_FOUND, "OFFERWALL_UNAVAILABLE", message);
    }
}
