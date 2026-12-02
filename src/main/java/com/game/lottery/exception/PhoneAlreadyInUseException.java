package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * The phone number is already bound to another active account. HTTP 409 PHONE_ALREADY_IN_USE.
 */
public class PhoneAlreadyInUseException extends ApiException {

    public PhoneAlreadyInUseException(String message) {
        super(HttpStatus.CONFLICT, "PHONE_ALREADY_IN_USE", message);
    }
}
