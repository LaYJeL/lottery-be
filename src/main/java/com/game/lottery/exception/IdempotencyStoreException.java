package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * A response could not be stored for, or restored from, an idempotency key (serialization failure). Details are
 * logged, the client sees a generic message. HTTP 500 INTERNAL_ERROR.
 */
public class IdempotencyStoreException extends ApiException {

    public IdempotencyStoreException(String message, Throwable cause) {
        super(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", message, cause);
    }
}
