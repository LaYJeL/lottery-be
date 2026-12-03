package com.game.lottery.service.ledger;

import com.game.lottery.enums.LedgerReferenceType;
import com.game.lottery.enums.PointsTransactionType;

import java.util.UUID;

/**
 * What to post (spec 6.6).
 *
 * @param userId         the single user whose accounts are locked
 * @param idempotencyKey deterministic key of the business step (spec 6.3)
 * @param description    nullable, at most 255 characters (e.g. offer or option title)
 * @param createdBy      nullable (system)
 */
public record PostingSpec(
        UUID userId,
        PointsTransactionType type,
        LedgerReferenceType referenceType,
        UUID referenceId,
        String idempotencyKey,
        String description,
        UUID createdBy) {
}
