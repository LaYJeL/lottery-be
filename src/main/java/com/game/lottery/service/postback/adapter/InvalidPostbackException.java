package com.game.lottery.service.postback.adapter;

/**
 * A verified postback that cannot be parsed (spec 7.2). Plain {@link RuntimeException}: it never reaches the
 * {@code GlobalExceptionHandler}; {@code PostbackService} maps it to {@code INVALID_REQUEST} (400 {@code INVALID}).
 */
public class InvalidPostbackException extends RuntimeException {

    public InvalidPostbackException(String reason) {
        super(reason);
    }
}
