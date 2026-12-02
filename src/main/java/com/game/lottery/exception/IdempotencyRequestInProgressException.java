package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * A request with the same idempotency key is still being processed. HTTP 409 IDEMPOTENCY_IN_PROGRESS.
 */
public class IdempotencyRequestInProgressException extends ApiException {

    public IdempotencyRequestInProgressException(String message) {
        super(HttpStatus.CONFLICT, "IDEMPOTENCY_IN_PROGRESS", message);
    }
}
