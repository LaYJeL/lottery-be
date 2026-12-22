package com.game.lottery.enums;

/**
 * Postback adapter used by an advertiser network (spec 7.2).
 */
public enum NetworkAdapterType {
    BITLABS(true),
    CPX_RESEARCH(true),
    GENERIC(false);

    private final boolean offerwall;

    NetworkAdapterType(boolean offerwall) {
        this.offerwall = offerwall;
    }

    /** {@code true}: callbacks name the user by the offerwall uid; {@code false}: by the click id of an own offer. */
    public boolean isOfferwall() {
        return offerwall;
    }
}
