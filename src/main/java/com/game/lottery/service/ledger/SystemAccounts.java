package com.game.lottery.service.ledger;

import java.util.UUID;

/**
 * Fixed ids of the system points accounts seeded by changeset 019-3 (spec 6.1). System accounts are never locked or
 * updated; their balance is the sum of their entries.
 */
public final class SystemAccounts {

    /** Source of all issued points; reversals return here (derived balance &lt;= 0). */
    public static final UUID ISSUANCE_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    /** Sink for points consumed by fulfilled redemptions (derived balance &gt;= 0). */
    public static final UUID REDEMPTION_PAYOUT_ID = UUID.fromString("00000000-0000-0000-0000-000000000002");

    private SystemAccounts() {
    }

    public static boolean isSystemAccount(UUID accountId) {
        return ISSUANCE_ID.equals(accountId) || REDEMPTION_PAYOUT_ID.equals(accountId);
    }
}
