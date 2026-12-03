package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * An offer with the same unique key already exists. HTTP 409 OFFER_ALREADY_EXISTS.
 */
public class OfferAlreadyExistsException extends ApiException {

    public OfferAlreadyExistsException(String message) {
        super(HttpStatus.CONFLICT, "OFFER_ALREADY_EXISTS", message);
    }
}
