package com.game.lottery.enums;

/**
 * Reasons a user cannot redeem right now (spec 8.2 step 4, 9.2 eligibility).
 */
public enum RedemptionBlockReason {
    PHONE_NOT_VERIFIED,
    ACCOUNT_RESTRICTED,
    HAS_DEBT,
    PENDING_EXISTS,
    ACCOUNT_TOO_NEW,
    INSUFFICIENT_MATURED_POINTS,
    CAP_REACHED
}
