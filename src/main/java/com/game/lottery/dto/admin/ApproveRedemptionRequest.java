package com.game.lottery.dto.admin;

import jakarta.validation.constraints.Size;

/**
 * Approves a pending redemption (spec 8.3). At least one of {@code voucherCode} / {@code fulfillmentReference} must
 * be non-blank (checked by the service, 400 {@code VALIDATION_FAILED}). The voucher code is never logged.
 */
public record ApproveRedemptionRequest(
        @Size(max = 512) String voucherCode,
        @Size(max = 255) String fulfillmentReference,
        @Size(max = 1000) String adminNote) {

    @Override
    public String toString() {
        return "ApproveRedemptionRequest[voucherCode=" + (voucherCode == null ? "null" : "***")
                + ", fulfillmentReference=" + fulfillmentReference + ", adminNote=" + adminNote + "]";
    }
}
