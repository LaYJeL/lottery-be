package com.game.lottery.service.ledger;

import com.game.lottery.service.ledger.PointsAccountService.UserAccounts;

import java.util.UUID;

/** Test factory for ledger value objects. */
final class LedgerTestData {

    private LedgerTestData() {
    }

    static UserAccounts accounts() {
        return new UserAccounts(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
    }

    static LockedBalances balances(UserAccounts ids, long pending, long available, long reserved, long debt) {
        return new LockedBalances(ids, pending, available, reserved, debt);
    }
}
