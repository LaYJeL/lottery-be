package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * A programming error or an internal invariant that can only break through a bug or a broken deployment (an unknown
 * rate-limit policy name, a missing mandatory JCA algorithm, an impossible enum branch, an admin action without an
 * authenticated actor). Details are logged, the client sees a generic message. HTTP 500 INTERNAL_ERROR.
 */
public class InternalInvariantException extends ApiException {

    public InternalInvariantException(String message) {
        super(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", message);
    }

    public InternalInvariantException(String message, Throwable cause) {
        super(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", message, cause);
    }
}
