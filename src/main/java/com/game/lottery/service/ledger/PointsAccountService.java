package com.game.lottery.service.ledger;

import java.util.UUID;

/** Lazily creates the four points accounts of a user (spec 6.1). */
public interface PointsAccountService {

    /** Upserts the user's accounts ({@code ON CONFLICT DO NOTHING}) and returns their ids. */
    UserAccounts ensureUserAccounts(UUID userId);

    /** Ids of the four accounts of one user. */
    record UserAccounts(UUID pending, UUID available, UUID reserved, UUID debt) {

        public boolean contains(UUID accountId) {
            return pending.equals(accountId) || available.equals(accountId) || reserved.equals(accountId)
                    || debt.equals(accountId);
        }
    }
}
