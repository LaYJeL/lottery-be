package com.game.lottery.service.ledger;

import java.util.ArrayList;
import java.util.List;

/**
 * Balance-dependent leg arithmetic of spec 6.4, always applied to {@link LockedBalances} read under the row lock.
 * Zero legs are omitted.
 */
public final class LegMath {

    private LegMath() {
    }

    /** Split of a credit into the debt settlement {@code s = min(amount, D)} and the rest for AVAILABLE. */
    public record DebtSettlement(long toDebt, long toAvailable) {
    }

    /** Split of a clawback: {@code a = min(P, AVAILABLE)} taken from AVAILABLE, {@code d = P − a} becomes debt. */
    public record Clawback(long fromAvailable, long newDebt) {
    }

    /** Debt-settlement rule: every credit into AVAILABLE first settles debt. */
    public static DebtSettlement debtSettlement(long amount, LockedBalances locked) {
        long settled = Math.min(amount, locked.debt());
        return new DebtSettlement(settled, amount - settled);
    }

    /** Credit-side legs of a credit into AVAILABLE: {@code USER_DEBT +s}, {@code USER_AVAILABLE +(amount − s)}. */
    public static List<LedgerLeg> settleDebt(long amount, LockedBalances locked) {
        DebtSettlement split = debtSettlement(amount, locked);
        List<LedgerLeg> legs = new ArrayList<>(2);
        addIfNonZero(legs, new LedgerLeg(locked.ids().debt(), split.toDebt()));
        addIfNonZero(legs, new LedgerLeg(locked.ids().available(), split.toAvailable()));
        return legs;
    }

    /** Clawback split; never touches PENDING or REDEEM_RESERVED. */
    public static Clawback clawbackSplit(long points, LockedBalances locked) {
        long fromAvailable = Math.min(points, locked.available());
        return new Clawback(fromAvailable, points - fromAvailable);
    }

    /** User-side legs of a clawback: {@code USER_AVAILABLE −a}, {@code USER_DEBT −d}. */
    public static List<LedgerLeg> clawback(long points, LockedBalances locked) {
        Clawback split = clawbackSplit(points, locked);
        List<LedgerLeg> legs = new ArrayList<>(2);
        addIfNonZero(legs, new LedgerLeg(locked.ids().available(), -split.fromAvailable()));
        addIfNonZero(legs, new LedgerLeg(locked.ids().debt(), -split.newDebt()));
        return legs;
    }

    static void addIfNonZero(List<LedgerLeg> legs, LedgerLeg leg) {
        if (leg.amount() != 0) {
            legs.add(leg);
        }
    }
}
