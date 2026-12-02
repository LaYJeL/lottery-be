package com.game.lottery.enums;

/**
 * Points ledger account types (spec 6.1). User accounts carry a cached balance; system accounts never do.
 */
public enum PointsAccountType {
    USER_PENDING,
    USER_AVAILABLE,
    USER_REDEEM_RESERVED,
    USER_DEBT,
    SYSTEM_ISSUANCE,
    SYSTEM_REDEMPTION_PAYOUT
}
