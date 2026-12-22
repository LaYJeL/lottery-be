package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * Codes are not sent to numbers of this country ({@code app.phone-verification.allowed-calling-codes}). HTTP 400
 * PHONE_COUNTRY_NOT_SUPPORTED.
 */
public class PhoneCountryNotSupportedException extends ApiException {

    public PhoneCountryNotSupportedException(String message) {
        super(HttpStatus.BAD_REQUEST, "PHONE_COUNTRY_NOT_SUPPORTED", message);
    }
}
