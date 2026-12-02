package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * No points rate is configured for a payout currency; details are logged, the client sees a generic message. HTTP 500 INTERNAL_ERROR.
 */
public class CurrencyNotConfiguredException extends ApiException {

    public CurrencyNotConfiguredException(String message) {
        super(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", message);
    }

    public CurrencyNotConfiguredException(String message, Throwable cause) {
        super(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", message, cause);
    }
}
