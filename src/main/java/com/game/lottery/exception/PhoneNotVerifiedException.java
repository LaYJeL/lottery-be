package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * The operation requires a verified phone number. HTTP 403 PHONE_NOT_VERIFIED.
 */
public class PhoneNotVerifiedException extends ApiException {

    public PhoneNotVerifiedException(String message) {
        super(HttpStatus.FORBIDDEN, "PHONE_NOT_VERIFIED", message);
    }
}
