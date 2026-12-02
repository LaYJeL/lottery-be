package com.game.lottery.service.ledger;

import java.util.UUID;

/** One signed leg of a posting; positive = the account balance increases (spec 6.2). */
public record LedgerLeg(UUID accountId, long amount) {
}
