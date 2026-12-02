package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * The offer exists but cannot be used by this user right now (inactive, geo mismatch, ...). HTTP 400 OFFER_NOT_AVAILABLE.
 */
public class OfferNotAvailableException extends ApiException {

    public OfferNotAvailableException(String message) {
        super(HttpStatus.BAD_REQUEST, "OFFER_NOT_AVAILABLE", message);
    }
}
