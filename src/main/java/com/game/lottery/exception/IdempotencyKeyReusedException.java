package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * The idempotency key was already used for a different request. HTTP 422 IDEMPOTENCY_KEY_REUSED.
 */
public class IdempotencyKeyReusedException extends ApiException {

    public IdempotencyKeyReusedException(String message) {
        super(HttpStatus.UNPROCESSABLE_ENTITY, "IDEMPOTENCY_KEY_REUSED", message);
    }
}
