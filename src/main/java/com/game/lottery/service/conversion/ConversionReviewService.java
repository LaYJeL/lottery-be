package com.game.lottery.service.conversion;

import com.game.lottery.config.ConversionsProperties;
import com.game.lottery.dto.admin.AdminConversionDto;
import com.game.lottery.dto.admin.ReviewConversionRequest;
import com.game.lottery.enums.AdminAuditAction;
import com.game.lottery.enums.ConversionEventKind;
import com.game.lottery.enums.ConversionEventSource;
import com.game.lottery.enums.ConversionReviewAction;
import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.exception.ConversionNotFoundException;
import com.game.lottery.exception.CurrencyNotConfiguredException;
import com.game.lottery.exception.InvalidConversionStateException;
import com.game.lottery.exception.InvalidRequestException;
import com.game.lottery.exception.SelfActionForbiddenException;
import com.game.lottery.mapper.ConversionMapper;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.model.Conversion;
import com.game.lottery.model.ConversionEvent;
import com.game.lottery.persistence.LockTimeouts;
import com.game.lottery.repository.ConversionEventRepository;
import com.game.lottery.repository.ConversionRepository;
import com.game.lottery.repository.ConversionRepository.ConversionReference;
import com.game.lottery.security.CurrentUser;
import com.game.lottery.service.audit.AdminAuditService;
import com.game.lottery.service.conversion.ConversionHistoryRecorder.Change;
import com.game.lottery.service.gamification.RewardBonus;
import com.game.lottery.service.ledger.ConversionLedgerOps;
import com.game.lottery.service.ledger.PointsAccountService;
import com.game.lottery.service.ledger.RewardCalculator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Admin review of conversions (spec 8.4): {@code UNDER_REVIEW} → CREDIT / REJECT; frozen ({@code review_required})
 * PENDING/APPROVED → APPLY_REVERSAL / DISMISS. Runs under the reference's advisory lock and the conversion row lock,
 * so it is serialized with postbacks of the same reference and with the hold release. Every action is audited.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConversionReviewService {

    static final String ENTITY_TYPE = "CONVERSION";
    static final String CREDIT_DESCRIPTION = "Offer reward";
    static final String ADMIN_EVENT_KEY_PREFIX = "ADMIN:";

    private final ConversionRepository conversionRepository;
    private final ConversionEventRepository eventRepository;
    private final ConversionLocks conversionLocks;
    private final LockTimeouts lockTimeouts;
    private final RewardCalculator rewardCalculator;
    private final PointsAccountService pointsAccountService;
    private final ConversionLedgerOps ledgerOps;
    private final ConversionHistoryRecorder historyRecorder;
    private final ConversionStateResolver stateResolver;
    private final AdminAuditService adminAuditService;
    private final ConversionMapper conversionMapper;
    private final ConversionsProperties conversionsProperties;
    private final Clock clock;

    /** Audit snapshot of the reviewed state (no payout secrets exist on a conversion; the action is in "after"). */
    record ConversionAuditSnapshot(ConversionStatus status, boolean reviewRequired, int cycle, long rewardPoints,
            ConversionReviewAction action) {

        static ConversionAuditSnapshot of(Conversion c, ConversionReviewAction action) {
            return new ConversionAuditSnapshot(c.getStatus(), c.isReviewRequired(), c.getCycle(), c.getRewardPoints(),
                    action);
        }
    }

    @Transactional
    public AdminConversionDto review(UUID conversionId, ReviewConversionRequest request) {
        UUID adminId = CurrentUser.get();
        Instant now = Instant.now(clock);
        lockTimeouts.apply();
        ConversionReference reference = conversionRepository.findReferenceById(conversionId)
                .orElseThrow(() -> notFound(conversionId));
        conversionLocks.lockReference(reference.getNetworkId(), reference.getExternalTxnId());
        Conversion conversion = conversionRepository.findByIdForUpdate(conversionId)
                .orElseThrow(() -> notFound(conversionId));
        if (conversion.getUserId().equals(adminId)) {
            throw new SelfActionForbiddenException("Admins cannot review their own conversions");
        }

        ConversionAuditSnapshot before = ConversionAuditSnapshot.of(conversion, null);
        ConversionReviewAction action = request.action();
        String note = request.note().trim();
        switch (action) {
            case CREDIT -> credit(conversion, note, adminId, now);
            case REJECT -> reject(conversion, note, adminId, now);
            case APPLY_REVERSAL -> applyReversal(conversion, note, adminId, now);
            case DISMISS -> dismiss(conversion, note, adminId, now);
        }
        conversionRepository.flush();

        adminAuditService.record(AdminAuditAction.CONVERSION_REVIEW, ENTITY_TYPE, conversion.getId(), before,
                ConversionAuditSnapshot.of(conversion, action), note);
        log.info("Conversion reviewed conversionId={} userId={} action={} from={} to={} reviewRequired={} adminId={}",
                conversion.getId(), conversion.getUserId(), action, before.status(), conversion.getStatus(),
                conversion.isReviewRequired(), adminId);
        return conversionMapper.toAdminDto(conversion);
    }

    /**
     * {@code UNDER_REVIEW} → recompute the points with the snapshot margin and bonus rate and apply the net of the
     * reference's events: credited or reversed (no ledger). Credited at cycle 0: L1, original {@code hold_until} kept (8.4).
     * Credited at cycle &gt; 0 (a reinstatement held while the network was quarantined): L5 with a fresh hold,
     * {@code hold_until = max(hold_until, now + hold)}, as the L5 row of 6.4 and the resolver path (7.6.2 step 8)
     * prescribe; the cycle-0 hold has usually run out by then.
     */
    private void credit(Conversion c, String note, UUID adminId, Instant now) {
        requireUnderReview(c, ConversionReviewAction.CREDIT);
        long points;
        try {
            points = rewardCalculator.rewardPoints(c.getPayoutAmount(), c.getPayoutCurrency(), c.getMarginApplied());
        } catch (CurrencyNotConfiguredException ex) {
            throw new InvalidRequestException("No points rate is configured for currency " + c.getPayoutCurrency()
                    + "; add it to app.points.points-per-unit before crediting");
        } catch (ArithmeticException ex) {
            throw new InvalidRequestException("The payout cannot be converted to points");
        }
        if (c.getOffer() != null) {
            points = Math.min(points, c.getOffer().getRewardPoints());
        }

        List<ConversionEvent> events = eventRepository.findByNetworkIdAndConversionRefOrderByReceivedAtAscIdAsc(
                c.getNetwork().getId(), c.getExternalTxnId());
        int net = 0;
        boolean mismatch = false;
        for (ConversionEvent e : events) {
            if (!ConversionStateResolver.matching(e, c.getPayoutAmount())) {
                mismatch |= c.getReviewDismissedAt() == null || e.getReceivedAt().isAfter(c.getReviewDismissedAt());
            } else {
                net += e.getKind() == ConversionEventKind.REVERSAL ? -1 : 1;
            }
        }

        long bonusPoints = RewardBonus.points(points, c.getBonusRate());
        c.setRewardPoints(points + bonusPoints);
        c.setBonusPoints(bonusPoints);
        String reason = reason(ConversionReviewAction.CREDIT, note);
        if (net <= 0) {
            c.setStatus(ConversionStatus.REVERSED);
            c.setReversedAt(now);
            c.setReversalReason(truncate(note));
            c.setClawbackPoints(0);
            c.setDebtPoints(0);
            if (mismatch) {
                log.error("reconciliation amount mismatch on reversed conversion conversionId={}", c.getId());
            }
            historyRecorder.record(c, new Change(ConversionStatus.UNDER_REVIEW, reason, null, null, adminId), now);
            return;
        }

        c.setStatus(ConversionStatus.PENDING);
        c.setReversedAt(null);
        c.setReversalReason(null);
        c.setClawbackPoints(0);
        c.setDebtPoints(0);
        c.setApprovedAt(null);
        c.setReleaseAttempts(0);
        c.setNextReleaseAttemptAt(null);
        c.setLastReleaseError(null);
        c.setReviewRequired(mismatch);
        c.setReviewReason(mismatch ? ConversionStateResolver.REASON_MISMATCH : null);
        if (c.getCycle() > 0) {
            Instant freshHold = now.plus(Duration.ofDays(HoldPeriods.holdDays(c.getNetwork().getHoldDays(), null,
                    conversionsProperties.getMaxHoldDays())));
            if (c.getHoldUntil() == null || c.getHoldUntil().isBefore(freshHold)) {
                c.setHoldUntil(freshHold);
            }
        }
        conversionRepository.flush();
        pointsAccountService.ensureUserAccounts(c.getUserId());
        UUID txnId = (c.getCycle() == 0 ? ledgerOps.postPendingCredit(c, CREDIT_DESCRIPTION, adminId)
                : ledgerOps.postReinstateCredit(c, CREDIT_DESCRIPTION, adminId)).orElse(null);
        historyRecorder.record(c, new Change(ConversionStatus.UNDER_REVIEW, reason, null, txnId, adminId), now);
    }

    private void reject(Conversion c, String note, UUID adminId, Instant now) {
        requireUnderReview(c, ConversionReviewAction.REJECT);
        c.setStatus(ConversionStatus.REJECTED);
        historyRecorder.record(c, new Change(ConversionStatus.UNDER_REVIEW, reason(ConversionReviewAction.REJECT,
                note), null, null, adminId), now);
    }

    /** Frozen conversion → ADMIN reversal event, unfreeze, then the resolver applies L3 / L4. */
    private void applyReversal(Conversion c, String note, UUID adminId, Instant now) {
        requireFrozen(c, ConversionReviewAction.APPLY_REVERSAL);
        ConversionEvent event = eventRepository.save(ConversionEvent.builder()
                .networkId(c.getNetwork().getId())
                .providerEventKey(ADMIN_EVENT_KEY_PREFIX + UUID.randomUUID())
                .conversionRef(c.getExternalTxnId())
                .kind(ConversionEventKind.REVERSAL)
                .source(ConversionEventSource.ADMIN)
                .signedAmount(c.getPayoutAmount().negate())
                .createdBy(adminId)
                .receivedAt(now)
                .build());
        unfreeze(c, ConversionReviewAction.APPLY_REVERSAL, note, event.getId(), adminId, now);
        stateResolver.resolve(network(c), c.getExternalTxnId(), now, adminId, truncate(note), event.getId());
    }

    /** Frozen conversion → unfreeze, reset the release backoff, then the resolver applies matching events. */
    private void dismiss(Conversion c, String note, UUID adminId, Instant now) {
        requireFrozen(c, ConversionReviewAction.DISMISS);
        c.setReleaseAttempts(0);
        c.setNextReleaseAttemptAt(null);
        unfreeze(c, ConversionReviewAction.DISMISS, note, null, adminId, now);
        stateResolver.resolve(network(c), c.getExternalTxnId(), now, adminId, null, null);
    }

    private void unfreeze(Conversion c, ConversionReviewAction action, String note, UUID eventId, UUID adminId,
            Instant now) {
        c.setReviewRequired(false);
        c.setReviewReason(null);
        c.setReviewDismissedAt(now);
        historyRecorder.record(c, new Change(c.getStatus(), reason(action, note), eventId, null, adminId), now);
    }

    private static AdvertiserNetwork network(Conversion c) {
        return c.getNetwork();
    }

    private static void requireUnderReview(Conversion c, ConversionReviewAction action) {
        if (c.getStatus() != ConversionStatus.UNDER_REVIEW) {
            throw invalidState(c, action);
        }
    }

    private static void requireFrozen(Conversion c, ConversionReviewAction action) {
        boolean creditedState = c.getStatus() == ConversionStatus.PENDING || c.getStatus() == ConversionStatus.APPROVED;
        if (!creditedState || !c.isReviewRequired()) {
            throw invalidState(c, action);
        }
    }

    private static InvalidConversionStateException invalidState(Conversion c, ConversionReviewAction action) {
        return new InvalidConversionStateException("Action " + action + " is not allowed for a conversion in status "
                + c.getStatus() + (c.isReviewRequired() ? " (frozen for review)" : ""));
    }

    private static String reason(ConversionReviewAction action, String note) {
        return "admin " + action.name().toLowerCase(Locale.ROOT) + ": " + note;
    }

    private static String truncate(String text) {
        int max = ConversionHistoryRecorder.MAX_REASON;
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static ConversionNotFoundException notFound(UUID id) {
        return new ConversionNotFoundException("Conversion not found: " + id);
    }
}
