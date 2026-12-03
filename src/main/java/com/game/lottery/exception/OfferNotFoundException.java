package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * The requested offer does not exist. HTTP 404 OFFER_NOT_FOUND.
 */
public class OfferNotFoundException extends ApiException {

    public OfferNotFoundException(String message) {
        super(HttpStatus.NOT_FOUND, "OFFER_NOT_FOUND", message);
    }
}
