package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * A rate limit or durable send cap was hit. The handler adds a {@code Retry-After} header with
 * {@link #getRetryAfterSeconds()} (at least 1). HTTP 429 RATE_LIMITED.
 */
public class RateLimitExceededException extends ApiException {

    private final long retryAfterSeconds;

    public RateLimitExceededException(long retryAfterSeconds) {
        super(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Too many requests, retry later");
        this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}
