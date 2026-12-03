package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * The redemption option is not active. HTTP 400 REDEMPTION_OPTION_INACTIVE.
 */
public class RedemptionOptionInactiveException extends ApiException {

    public RedemptionOptionInactiveException(String message) {
        super(HttpStatus.BAD_REQUEST, "REDEMPTION_OPTION_INACTIVE", message);
    }
}
