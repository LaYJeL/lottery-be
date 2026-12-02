package com.game.lottery.enums;

/**
 * Money-relevant admin actions written to the admin audit log (spec 5.8).
 */
public enum AdminAuditAction {
    NETWORK_CREATE,
    NETWORK_UPDATE,
    OFFER_CREATE,
    OFFER_UPDATE,
    REDEMPTION_OPTION_CREATE,
    REDEMPTION_OPTION_UPDATE,
    REDEMPTION_APPROVE,
    REDEMPTION_REJECT,
    VOUCHER_VIEW,
    CONVERSION_REVIEW,
    PHONE_VERIFICATION_OVERRIDE
}
