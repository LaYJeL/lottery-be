package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * The state check passed but the ledger already holds the idempotency key (divergence); details are logged, the client sees a generic message. HTTP 500 INTERNAL_ERROR.
 */
public class DuplicateLedgerTransactionException extends ApiException {

    public DuplicateLedgerTransactionException(String message) {
        super(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", message);
    }

    public DuplicateLedgerTransactionException(String message, Throwable cause) {
        super(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", message, cause);
    }
}
