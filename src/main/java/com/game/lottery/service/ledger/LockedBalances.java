package com.game.lottery.service.ledger;

/**
 * Fresh balances read under {@code FOR UPDATE} (spec 6.6); {@code debt} is {@code abs(USER_DEBT.balance) >= 0}.
 * Leg builders compute every balance-dependent amount from these values only.
 */
public record LockedBalances(PointsAccountService.UserAccounts ids,
                             long pending, long available, long reserved, long debt) {
}
