package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * An advertiser network with the same code or secret reference already exists. HTTP 409 NETWORK_ALREADY_EXISTS.
 */
public class NetworkAlreadyExistsException extends ApiException {

    public NetworkAlreadyExistsException(String message) {
        super(HttpStatus.CONFLICT, "NETWORK_ALREADY_EXISTS", message);
    }
}
