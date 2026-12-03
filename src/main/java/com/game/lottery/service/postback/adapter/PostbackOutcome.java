package com.game.lottery.service.postback.adapter;

import com.game.lottery.enums.PostbackProcessingStatus;
import com.game.lottery.exception.InternalInvariantException;

/**
 * Result of handling one postback (spec 7.2, 7.7). All values except {@link #UNKNOWN_NETWORK} (no row is written)
 * have a {@link PostbackProcessingStatus} of the same name.
 */
public enum PostbackOutcome {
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
    UNKNOWN_NETWORK,
    CONFIG_ERROR,
    INTERNAL_ERROR;

    /** The raw-log status of this outcome. */
    public PostbackProcessingStatus toProcessingStatus() {
        if (this == UNKNOWN_NETWORK) {
            throw new InternalInvariantException("UNKNOWN_NETWORK has no raw-log row");
        }
        return PostbackProcessingStatus.valueOf(name());
    }
}
