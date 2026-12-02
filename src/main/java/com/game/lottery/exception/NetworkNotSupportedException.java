package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * The operation is not supported for this network type. HTTP 400 NETWORK_NOT_SUPPORTED.
 */
public class NetworkNotSupportedException extends ApiException {

    public NetworkNotSupportedException(String message) {
        super(HttpStatus.BAD_REQUEST, "NETWORK_NOT_SUPPORTED", message);
    }
}
