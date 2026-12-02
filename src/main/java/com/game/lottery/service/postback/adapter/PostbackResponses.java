package com.game.lottery.service.postback.adapter;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/**
 * Default outcome → HTTP mapping of spec 7.7 (plain-text body). Used by both P0 adapters and for unknown networks.
 */
public final class PostbackResponses {

    static final String OK = "OK";
    static final String INVALID = "INVALID";
    static final String FORBIDDEN = "FORBIDDEN";
    static final String NOT_FOUND = "NOT_FOUND";
    static final String ERROR = "ERROR";

    private PostbackResponses() {
    }

    public static ResponseEntity<String> of(PostbackOutcome outcome) {
        return switch (outcome) {
            case APPLIED, DUPLICATE, IGNORED, UNKNOWN_USER, UNKNOWN_CLICK, UNMATCHED, NEEDS_REVIEW ->
                    plain(HttpStatus.OK, OK);
            case INVALID_REQUEST -> plain(HttpStatus.BAD_REQUEST, INVALID);
            case REJECTED_IP, REJECTED_SIGNATURE, REJECTED_DISABLED -> plain(HttpStatus.FORBIDDEN, FORBIDDEN);
            case UNKNOWN_NETWORK -> plain(HttpStatus.NOT_FOUND, NOT_FOUND);
            case CONFIG_ERROR, INTERNAL_ERROR -> plain(HttpStatus.INTERNAL_SERVER_ERROR, ERROR);
        };
    }

    private static ResponseEntity<String> plain(HttpStatus status, String body) {
        return ResponseEntity.status(status).contentType(MediaType.TEXT_PLAIN).body(body);
    }
}
