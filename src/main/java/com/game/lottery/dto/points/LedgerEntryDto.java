package com.game.lottery.dto.points;

import com.game.lottery.enums.LedgerReferenceType;
import com.game.lottery.enums.PointsTransactionType;

import java.time.Instant;
import java.util.UUID;

/**
 * One entry on the caller's own points accounts (spec 9.2, 6.7). {@code accountType} is {@code PENDING},
 * {@code AVAILABLE}, {@code REDEEM_RESERVED} or {@code DEBT}; for DEBT rows a positive {@code amount} means "owed
 * points increased" and {@code balanceAfter} is the (positive) amount owed.
 */
public record LedgerEntryDto(
        UUID id,
        UUID transactionId,
        PointsTransactionType transactionType,
        String accountType,
        long amount,
        Long balanceAfter,
        LedgerReferenceType referenceType,
        UUID referenceId,
        String description,
        Instant createdAt) {
}
