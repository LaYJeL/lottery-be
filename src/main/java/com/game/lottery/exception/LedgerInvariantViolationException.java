package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * A points ledger invariant would be violated; details are logged, the client sees a generic message. HTTP 500 INTERNAL_ERROR.
 */
public class LedgerInvariantViolationException extends ApiException {

    public LedgerInvariantViolationException(String message) {
        super(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", message);
    }

    public LedgerInvariantViolationException(String message, Throwable cause) {
        super(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", message, cause);
    }
}
