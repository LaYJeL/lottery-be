package com.game.lottery.service.ledger;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * The only writer of points balances and ledger rows (spec 6.6). Callers own the transaction
 * ({@code Propagation.MANDATORY}).
 */
public interface LedgerService {

    /**
     * Locks the user's accounts, computes the legs from the locked balances and posts one balanced transaction.
     * <ol>
     * <li>{@code pointsAccountService.ensureUserAccounts(spec.userId())}</li>
     * <li>lock all 4 user accounts ordered by id ({@code FOR UPDATE}) and build {@link LockedBalances}</li>
     * <li>idempotency key already posted ⇒ {@code DuplicateLedgerTransactionException}</li>
     * <li>{@code legs = legBuilder.apply(locked)} — may throw a domain exception to abort; empty ⇒
     * {@code Optional.empty()}</li>
     * <li>merge same-account legs, drop zero legs, validate (≥ 2 legs, Σ = 0, only this user's and system accounts),
     * pre-check I4 ⇒ {@code InsufficientPointsException}</li>
     * <li>update user balances ({@code RETURNING balance}) and insert the transaction and its entries</li>
     * </ol>
     *
     * @return the transaction id, or empty when the builder returned no legs
     * @throws com.game.lottery.exception.LedgerInvariantViolationException unbalanced / foreign-account postings
     */
    Optional<UUID> post(PostingSpec spec, Function<LockedBalances, List<LedgerLeg>> legBuilder);
}
