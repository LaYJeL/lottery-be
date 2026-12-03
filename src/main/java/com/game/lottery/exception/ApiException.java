package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * Base class for domain exceptions that carry their HTTP status and machine-readable error code. Handled by a single
 * {@code GlobalExceptionHandler} method that renders {@code ErrorResponse(status, error = errorCode, message, path)}.
 * For 5xx statuses the client only sees a generic message; details are logged.
 */
public abstract class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String errorCode;

    protected ApiException(HttpStatus status, String errorCode, String message) {
        super(message);
        this.status = status;
        this.errorCode = errorCode;
    }

    protected ApiException(HttpStatus status, String errorCode, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
        this.errorCode = errorCode;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
