package com.game.lottery.exception;

import org.springframework.http.HttpStatus;

import java.time.Instant;

/**
 * The user does not (yet) satisfy the redemption eligibility rules. {@code eligibleFrom} is set only when eligibility
 * starts at a known instant (account too new), otherwise {@code null}. HTTP 403 REDEMPTION_NOT_ELIGIBLE.
 */
public class RedemptionNotEligibleException extends ApiException {

    private final Instant eligibleFrom;

    public RedemptionNotEligibleException(String message, Instant eligibleFrom) {
        super(HttpStatus.FORBIDDEN, "REDEMPTION_NOT_ELIGIBLE", message);
        this.eligibleFrom = eligibleFrom;
    }

    public Instant getEligibleFrom() {
        return eligibleFrom;
    }
}
