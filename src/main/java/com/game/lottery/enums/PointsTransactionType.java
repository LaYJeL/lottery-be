package com.game.lottery.enums;

/**
 * Business meaning of a points ledger transaction (spec 6.4, L1-L8).
 */
public enum PointsTransactionType {
    CONVERSION_PENDING_CREDIT,
    CONVERSION_RELEASE,
    CONVERSION_REVERSAL_PENDING,
    CONVERSION_REVERSAL_CLAWBACK,
    CONVERSION_REINSTATE_CREDIT,
    REDEMPTION_RESERVE,
    REDEMPTION_FULFILL,
    REDEMPTION_RELEASE
}
