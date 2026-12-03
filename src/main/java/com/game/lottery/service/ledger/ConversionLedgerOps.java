package com.game.lottery.service.ledger;

import com.game.lottery.enums.LedgerReferenceType;
import com.game.lottery.enums.PointsTransactionType;
import com.game.lottery.exception.LedgerInvariantViolationException;
import com.game.lottery.model.Conversion;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Ledger postings of the conversion flows L1–L5 (spec 6.4). Every method posts for the conversion's <b>current</b>
 * {@code cycle} (the caller increments the cycle before a reinstatement) and posts nothing when
 * {@code rewardPoints == 0}. The caller owns the transaction, holds the conversion row lock and records the status
 * change.
 */
@Slf4j
@Component
public class ConversionLedgerOps {

    static final String DEBT_CREATED_METRIC = "points.debt.created";

    private final LedgerService ledgerService;
    private final MeterRegistry meterRegistry;

    public ConversionLedgerOps(LedgerService ledgerService, ObjectProvider<MeterRegistry> meterRegistry) {
        this.ledgerService = ledgerService;
        this.meterRegistry = meterRegistry.getIfAvailable(() -> Metrics.globalRegistry);
    }

    /** Result of a clawback: the transaction (if any) and how the points were split. */
    public record ClawbackResult(Optional<UUID> transactionId, long clawbackPoints, long debtPoints) {
    }

    /** {@code conv:{conversionId}:c{cycle}:credit}. */
    public static String creditKey(Conversion conversion) {
        return key(conversion, "credit");
    }

    /** {@code conv:{conversionId}:c{cycle}:release}. */
    public static String releaseKey(Conversion conversion) {
        return key(conversion, "release");
    }

    /** {@code conv:{conversionId}:c{cycle}:reversal}. */
    public static String reversalKey(Conversion conversion) {
        return key(conversion, "reversal");
    }

    /** L1 — credit accepted at cycle 0: {@code SYSTEM_ISSUANCE −P}, {@code USER_PENDING +P}. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<UUID> postPendingCredit(Conversion conversion, String description, UUID actorId) {
        return postCredit(conversion, PointsTransactionType.CONVERSION_PENDING_CREDIT, description, actorId);
    }

    /** L5 — reinstatement credit (cycle already incremented): {@code SYSTEM_ISSUANCE −P}, {@code USER_PENDING +P}. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<UUID> postReinstateCredit(Conversion conversion, String description, UUID actorId) {
        return postCredit(conversion, PointsTransactionType.CONVERSION_REINSTATE_CREDIT, description, actorId);
    }

    /** L2 — hold release: {@code USER_PENDING −P}, {@code USER_DEBT +s}, {@code USER_AVAILABLE +(P−s)}. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<UUID> postRelease(Conversion conversion, String description, UUID actorId) {
        long points = conversion.getRewardPoints();
        if (points == 0) {
            return Optional.empty();
        }
        return ledgerService.post(spec(conversion, PointsTransactionType.CONVERSION_RELEASE, releaseKey(conversion),
                description, actorId), locked -> {
                    List<LedgerLeg> legs = new ArrayList<>();
                    legs.add(new LedgerLeg(locked.ids().pending(), -points));
                    legs.addAll(LegMath.settleDebt(points, locked));
                    return legs;
                });
    }

    /** L3 — reversal while PENDING: {@code USER_PENDING −P}, {@code SYSTEM_ISSUANCE +P}. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<UUID> postPendingReversal(Conversion conversion, String description, UUID actorId) {
        long points = conversion.getRewardPoints();
        if (points == 0) {
            return Optional.empty();
        }
        return ledgerService.post(spec(conversion, PointsTransactionType.CONVERSION_REVERSAL_PENDING,
                reversalKey(conversion), description, actorId), locked -> List.of(
                        new LedgerLeg(locked.ids().pending(), -points),
                        new LedgerLeg(SystemAccounts.ISSUANCE_ID, points)));
    }

    /**
     * L4 — reversal while APPROVED: {@code a = min(P, AVAILABLE)}, {@code d = P − a}: {@code USER_AVAILABLE −a},
     * {@code USER_DEBT −d}, {@code SYSTEM_ISSUANCE +P}. The split is computed from the locked balances and returned
     * so the caller can store {@code clawback_points} / {@code debt_points}.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public ClawbackResult postClawback(Conversion conversion, String description, UUID actorId) {
        long points = conversion.getRewardPoints();
        if (points == 0) {
            return new ClawbackResult(Optional.empty(), 0, 0);
        }
        AtomicReference<LegMath.Clawback> computed = new AtomicReference<>();
        String key = reversalKey(conversion);
        // A replay of the same key throws DuplicateLedgerTransactionException before the builder runs (6.6 step 3)
        Optional<UUID> transactionId = ledgerService.post(spec(conversion,
                PointsTransactionType.CONVERSION_REVERSAL_CLAWBACK, key, description, actorId),
                locked -> {
                    computed.set(LegMath.clawbackSplit(points, locked));
                    List<LedgerLeg> legs = new ArrayList<>(LegMath.clawback(points, locked));
                    legs.add(new LedgerLeg(SystemAccounts.ISSUANCE_ID, points));
                    return legs;
                });
        LegMath.Clawback split = computed.get();
        if (split == null) {
            throw new LedgerInvariantViolationException("Clawback " + key + " returned without computing its split");
        }
        long debt = split.newDebt();
        if (debt > 0) {
            meterRegistry.counter(DEBT_CREATED_METRIC).increment();
            log.warn("user debt created userId={} conversionId={} debtPoints={}", conversion.getUserId(),
                    conversion.getId(), debt);
        }
        return new ClawbackResult(transactionId, split.fromAvailable(), debt);
    }

    private Optional<UUID> postCredit(Conversion conversion, PointsTransactionType type, String description,
            UUID actorId) {
        long points = conversion.getRewardPoints();
        if (points == 0) {
            return Optional.empty();
        }
        return ledgerService.post(spec(conversion, type, creditKey(conversion), description, actorId),
                locked -> List.of(
                        new LedgerLeg(SystemAccounts.ISSUANCE_ID, -points),
                        new LedgerLeg(locked.ids().pending(), points)));
    }

    private static PostingSpec spec(Conversion conversion, PointsTransactionType type, String key,
            String description, UUID actorId) {
        return new PostingSpec(conversion.getUserId(), type, LedgerReferenceType.CONVERSION, conversion.getId(), key,
                description, actorId);
    }

    private static String key(Conversion conversion, String step) {
        return "conv:" + conversion.getId() + ":c" + conversion.getCycle() + ":" + step;
    }
}
