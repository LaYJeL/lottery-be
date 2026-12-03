package com.game.lottery.enums;

/**
 * Processing result stored on a raw postback log row (spec 5.5, 7.7).
 */
public enum PostbackProcessingStatus {
    RECEIVED,
    APPLIED,
    DUPLICATE,
    IGNORED,
    NEEDS_REVIEW,
    UNKNOWN_USER,
    UNKNOWN_CLICK,
    UNMATCHED,
    REJECTED_IP,
    REJECTED_SIGNATURE,
    REJECTED_DISABLED,
    INVALID_REQUEST,
    CONFIG_ERROR,
    INTERNAL_ERROR
}
