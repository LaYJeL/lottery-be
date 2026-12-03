package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * The daily or weekly redemption cap would be exceeded. HTTP 403 REDEMPTION_CAP_EXCEEDED.
 */
public class RedemptionCapExceededException extends ApiException {

    public RedemptionCapExceededException(String message) {
        super(HttpStatus.FORBIDDEN, "REDEMPTION_CAP_EXCEEDED", message);
    }
}
