package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * The X-Idempotency-Key header is missing or malformed. HTTP 400 IDEMPOTENCY_KEY_REQUIRED.
 */
public class IdempotencyKeyRequiredException extends ApiException {

    public IdempotencyKeyRequiredException(String message) {
        super(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED", message);
    }
}
