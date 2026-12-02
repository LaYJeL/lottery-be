package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

/**
 * The requested advertiser network does not exist. HTTP 404 NETWORK_NOT_FOUND.
 */
public class NetworkNotFoundException extends ApiException {

    public NetworkNotFoundException(String message) {
        super(HttpStatus.NOT_FOUND, "NETWORK_NOT_FOUND", message);
    }
}
