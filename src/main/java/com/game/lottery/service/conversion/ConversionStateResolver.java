package com.game.lottery.service.conversion;

import com.game.lottery.config.ConversionsProperties;
import com.game.lottery.enums.ConversionEventKind;
import com.game.lottery.enums.ConversionEventSource;
import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.enums.NetworkPostbackMode;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.model.Conversion;
import com.game.lottery.model.ConversionEvent;
import com.game.lottery.repository.ConversionEventRepository;
import com.game.lottery.repository.ConversionRepository;
import com.game.lottery.service.conversion.ConversionHistoryRecorder.Change;
import com.game.lottery.service.ledger.ConversionLedgerOps;
import com.game.lottery.service.ledger.ConversionLedgerOps.ClawbackResult;
import com.game.lottery.service.ledger.PointsAccountService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Derives a conversion's state from all events of its reference (spec 7.6.2). Runs inside the apply transaction,
 * after the reference's advisory lock and after the new event was inserted, so every event is seen exactly once in
 * {@code (received_at, id)} order whatever order the provider sent them in.
 */
@Slf4j
@Component
public class ConversionStateResolver {

    static final String REVIEW_FLAGGED_METRIC = "conversion.review_flagged";
    static final String REASON_MISMATCH = "reconciliation amount mismatch";
    static final String REASON_NETWORK_REVERSAL = "network reversal";
    static final String REASON_QUARANTINE_REINSTATEMENT = "reinstatement while quarantined";
    static final String REASON_REINSTATED = "network reinstatement";
    static final BigDecimal AMOUNT_TOLERANCE = new BigDecimal("0.0001");

    /** What the resolver did. */
    public enum Result {
        /** No conversion for the reference yet; the event stays durable for the credit or the re-match sweep. */
        UNMATCHED,
        NO_CHANGE,
        /** Non-matching reconciliation: {@code review_required} set, nothing applied. */
        NEEDS_REVIEW,
        REVERSED,
        REINSTATED,
        /** Reinstatement while the network is quarantined: {@code UNDER_REVIEW}, {@code cycle + 1}. */
        REINSTATED_FOR_REVIEW
    }

    /** Result and the resolved conversion ({@code null} when {@link Result#UNMATCHED}). */
    public record Resolution(Result result, UUID conversionId) {
    }

    private final ConversionRepository conversionRepository;
    private final ConversionEventRepository eventRepository;
    private final ConversionLedgerOps ledgerOps;
    private final PointsAccountService pointsAccountService;
    private final ConversionHistoryRecorder historyRecorder;
    private final ConversionsProperties conversionsProperties;
    private final MeterRegistry meterRegistry;

    public ConversionStateResolver(ConversionRepository conversionRepository,
            ConversionEventRepository eventRepository, ConversionLedgerOps ledgerOps,
            PointsAccountService pointsAccountService, ConversionHistoryRecorder historyRecorder,
            ConversionsProperties conversionsProperties, ObjectProvider<MeterRegistry> meterRegistry) {
        this.conversionRepository = conversionRepository;
        this.eventRepository = eventRepository;
        this.ledgerOps = ledgerOps;
        this.pointsAccountService = pointsAccountService;
        this.historyRecorder = historyRecorder;
        this.conversionsProperties = conversionsProperties;
        this.meterRegistry = meterRegistry.getIfAvailable(() -> Metrics.globalRegistry);
    }

    /** {@code resolve(network, conversionRef, now, actor)} of spec 7.6.2. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Resolution resolve(AdvertiserNetwork network, String conversionRef, Instant now, UUID actorId) {
        return resolve(network, conversionRef, now, actorId, null, null);
    }

    /**
     * @param note              reversal reason to store instead of {@code "network reversal"} (admin action)
     * @param triggeringEventId event that caused this run, recorded on history rows
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Resolution resolve(AdvertiserNetwork network, String conversionRef, Instant now, UUID actorId, String note,
            UUID triggeringEventId) {
        Optional<Conversion> found = conversionRepository.findByNetworkIdAndExternalTxnIdForUpdate(network.getId(),
                conversionRef);
        if (found.isEmpty()) {
            return new Resolution(Result.UNMATCHED, null);
        }
        Conversion c = found.get();
        List<ConversionEvent> events = eventRepository.findByNetworkIdAndConversionRefOrderByReceivedAtAscIdAsc(
                network.getId(), conversionRef);

        ConversionStatus status = c.getStatus();
        if (status == ConversionStatus.UNDER_REVIEW || status == ConversionStatus.REJECTED) {
            return new Resolution(Result.NO_CHANGE, c.getId());
        }

        boolean newMismatch = events.stream().anyMatch(e -> !matching(e, c.getPayoutAmount())
                && (c.getReviewDismissedAt() == null || e.getReceivedAt().isAfter(c.getReviewDismissedAt())));
        if (newMismatch && !c.isReviewRequired()) {
            if (status == ConversionStatus.REVERSED) {
                // review_required is only allowed on PENDING/APPROVED (ck_conversions_review): continue with the
                // matching events only and leave the mismatch to the logs
                log.error("reconciliation amount mismatch on reversed conversion conversionId={}", c.getId());
            } else {
                c.setReviewRequired(true);
                c.setReviewReason(REASON_MISMATCH);
                historyRecorder.record(c, new Change(status, REASON_MISMATCH, triggeringEventId, null, actorId), now);
                meterRegistry.counter(REVIEW_FLAGGED_METRIC).increment();
                log.error("Conversion flagged for review: reconciliation amount mismatch conversionId={}",
                        c.getId());
                return new Resolution(Result.NEEDS_REVIEW, c.getId());
            }
        }
        if (c.isReviewRequired()) {
            return new Resolution(Result.NO_CHANGE, c.getId());
        }

        int net = 0;
        for (ConversionEvent e : events) {
            if (matching(e, c.getPayoutAmount())) {
                net += e.getKind() == ConversionEventKind.REVERSAL ? -1 : 1;
            }
        }
        boolean targetCredited = net > 0;

        if (!targetCredited && (status == ConversionStatus.PENDING || status == ConversionStatus.APPROVED)) {
            return reverse(c, note, actorId, triggeringEventId, now);
        }
        if (targetCredited && status == ConversionStatus.REVERSED) {
            return reinstate(network, c, actorId, triggeringEventId, now);
        }
        return new Resolution(Result.NO_CHANGE, c.getId());
    }

    /**
     * {@code matching(e)} of spec 7.6.2: CREDIT, ADMIN, no amount, or {@code |abs(amount) − payout| <= 0.0001}.
     */
    public static boolean matching(ConversionEvent e, BigDecimal payout) {
        return e.getKind() == ConversionEventKind.CREDIT
                || e.getSource() == ConversionEventSource.ADMIN
                || e.getSignedAmount() == null
                || e.getSignedAmount().abs().subtract(payout).abs().compareTo(AMOUNT_TOLERANCE) <= 0;
    }

    private Resolution reverse(Conversion c, String note, UUID actorId, UUID eventId, Instant now) {
        ConversionStatus from = c.getStatus();
        String reason = note != null ? note : REASON_NETWORK_REVERSAL;
        UUID txnId;
        if (from == ConversionStatus.PENDING) {
            txnId = ledgerOps.postPendingReversal(c, reason, actorId).orElse(null);
        } else {
            ClawbackResult clawback = ledgerOps.postClawback(c, reason, actorId);
            txnId = clawback.transactionId().orElse(null);
            c.setClawbackPoints(clawback.clawbackPoints());
            c.setDebtPoints(clawback.debtPoints());
        }
        c.setStatus(ConversionStatus.REVERSED);
        c.setReversedAt(now);
        c.setReversalReason(reason);
        historyRecorder.record(c, new Change(from, reason, eventId, txnId, actorId), now);
        log.info("Conversion reversed conversionId={} userId={} from={} points={}", c.getId(), c.getUserId(), from,
                c.getRewardPoints());
        return new Resolution(Result.REVERSED, c.getId());
    }

    private Resolution reinstate(AdvertiserNetwork network, Conversion c, UUID actorId, UUID eventId, Instant now) {
        c.setCycle(c.getCycle() + 1);
        if (network.getPostbackMode() == NetworkPostbackMode.QUARANTINE) {
            c.setStatus(ConversionStatus.UNDER_REVIEW);
            c.setReviewReason(REASON_QUARANTINE_REINSTATEMENT);
            historyRecorder.record(c, new Change(ConversionStatus.REVERSED, REASON_QUARANTINE_REINSTATEMENT, eventId,
                    null, actorId), now);
            log.info("Conversion reinstatement held for review (network quarantined) conversionId={}", c.getId());
            return new Resolution(Result.REINSTATED_FOR_REVIEW, c.getId());
        }
        pointsAccountService.ensureUserAccounts(c.getUserId());
        UUID txnId = ledgerOps.postReinstateCredit(c, REASON_REINSTATED, actorId).orElse(null);
        c.setStatus(ConversionStatus.PENDING);
        c.setHoldUntil(now.plus(Duration.ofDays(HoldPeriods.holdDays(network.getHoldDays(), null,
                conversionsProperties.getMaxHoldDays()))));
        c.setReversedAt(null);
        c.setReversalReason(null);
        c.setClawbackPoints(0);
        c.setDebtPoints(0);
        c.setApprovedAt(null);
        c.setReleaseAttempts(0);
        c.setNextReleaseAttemptAt(null);
        c.setLastReleaseError(null);
        historyRecorder.record(c, new Change(ConversionStatus.REVERSED, REASON_REINSTATED, eventId, txnId, actorId),
                now);
        log.info("Conversion reinstated conversionId={} userId={} cycle={} points={}", c.getId(), c.getUserId(),
                c.getCycle(), c.getRewardPoints());
        return new Resolution(Result.REINSTATED, c.getId());
    }
}
