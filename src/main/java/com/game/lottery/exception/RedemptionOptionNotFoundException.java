package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * The requested redemption option does not exist. HTTP 404 REDEMPTION_OPTION_NOT_FOUND.
 */
public class RedemptionOptionNotFoundException extends ApiException {

    public RedemptionOptionNotFoundException(String message) {
        super(HttpStatus.NOT_FOUND, "REDEMPTION_OPTION_NOT_FOUND", message);
    }
}
