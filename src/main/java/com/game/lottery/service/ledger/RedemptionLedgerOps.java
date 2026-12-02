package com.game.lottery.service.ledger;

import com.game.lottery.enums.LedgerReferenceType;
import com.game.lottery.enums.PointsTransactionType;
import com.game.lottery.exception.AccountRestrictedException;
import com.game.lottery.exception.InsufficientPointsException;
import com.game.lottery.exception.LedgerInvariantViolationException;
import com.game.lottery.exception.UserHasDebtException;
import com.game.lottery.model.RedemptionRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Ledger postings of the redemption flows L6–L8 (spec 6.4). Availability and debt checks run inside the leg builder
 * against the balances locked by {@link LedgerService}. The caller owns the transaction and holds the redemption row
 * lock.
 */
@Component
@RequiredArgsConstructor
public class RedemptionLedgerOps {

    private final LedgerService ledgerService;

    /** {@code red:{redemptionId}:reserve}. */
    public static String reserveKey(RedemptionRequest redemption) {
        return "red:" + redemption.getId() + ":reserve";
    }

    /** {@code red:{redemptionId}:fulfill}. */
    public static String fulfillKey(RedemptionRequest redemption) {
        return "red:" + redemption.getId() + ":fulfill";
    }

    /** {@code red:{redemptionId}:release}. */
    public static String releaseKey(RedemptionRequest redemption) {
        return "red:" + redemption.getId() + ":release";
    }

    /**
     * L6 — reserve: {@code USER_AVAILABLE −R}, {@code USER_REDEEM_RESERVED +R}.
     *
     * @throws AccountRestrictedException  the user has debt (403 ACCOUNT_RESTRICTED)
     * @throws InsufficientPointsException AVAILABLE &lt; R (400 INSUFFICIENT_POINTS)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID reserve(RedemptionRequest redemption, String description) {
        long cost = redemption.getPointsCost();
        return post(redemption, PointsTransactionType.REDEMPTION_RESERVE, reserveKey(redemption), description,
                redemption.getUserId(), locked -> {
                    if (locked.debt() > 0) {
                        throw new AccountRestrictedException("Redemption is not possible while points are owed");
                    }
                    if (locked.available() < cost) {
                        throw new InsufficientPointsException("Not enough available points");
                    }
                    return List.of(new LedgerLeg(locked.ids().available(), -cost),
                            new LedgerLeg(locked.ids().reserved(), cost));
                });
    }

    /**
     * L7 — fulfil on admin approval: {@code USER_REDEEM_RESERVED −R}, {@code SYSTEM_REDEMPTION_PAYOUT +R}.
     *
     * @throws UserHasDebtException the user has debt (409 USER_HAS_DEBT; the admin should reject instead)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID fulfill(RedemptionRequest redemption, String description, UUID adminId) {
        long cost = redemption.getPointsCost();
        return post(redemption, PointsTransactionType.REDEMPTION_FULFILL, fulfillKey(redemption), description,
                adminId, locked -> {
                    if (locked.debt() > 0) {
                        throw new UserHasDebtException("The user owes points; reject the redemption instead");
                    }
                    return List.of(new LedgerLeg(locked.ids().reserved(), -cost),
                            new LedgerLeg(SystemAccounts.REDEMPTION_PAYOUT_ID, cost));
                });
    }

    /**
     * L8 — release on reject / cancel: {@code USER_REDEEM_RESERVED −R}, {@code USER_DEBT +s},
     * {@code USER_AVAILABLE +(R−s)}.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID release(RedemptionRequest redemption, String description, UUID actorId) {
        long cost = redemption.getPointsCost();
        return post(redemption, PointsTransactionType.REDEMPTION_RELEASE, releaseKey(redemption), description,
                actorId, locked -> {
                    List<LedgerLeg> legs = new ArrayList<>();
                    legs.add(new LedgerLeg(locked.ids().reserved(), -cost));
                    legs.addAll(LegMath.settleDebt(cost, locked));
                    return legs;
                });
    }

    private UUID post(RedemptionRequest redemption, PointsTransactionType type, String key, String description,
            UUID createdBy, java.util.function.Function<LockedBalances, List<LedgerLeg>> builder) {
        PostingSpec spec = new PostingSpec(redemption.getUserId(), type, LedgerReferenceType.REDEMPTION,
                redemption.getId(), key, description, createdBy);
        return ledgerService.post(spec, builder)
                .orElseThrow(() -> new LedgerInvariantViolationException("Redemption posting " + key + " was empty"));
    }
}
