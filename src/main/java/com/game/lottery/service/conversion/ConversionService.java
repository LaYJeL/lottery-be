package com.game.lottery.service.conversion;

import com.game.lottery.config.ClicksProperties;
import com.game.lottery.config.ConversionsProperties;
import com.game.lottery.config.PointsProperties;
import com.game.lottery.enums.ConversionEventKind;
import com.game.lottery.enums.ConversionEventSource;
import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.enums.NetworkPostbackMode;
import com.game.lottery.enums.PostbackEventKind;
import com.game.lottery.exception.CurrencyNotConfiguredException;
import com.game.lottery.exception.InternalInvariantException;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.model.Click;
import com.game.lottery.model.Conversion;
import com.game.lottery.model.ConversionEvent;
import com.game.lottery.model.Offer;
import com.game.lottery.model.OfferwallIdentity;
import com.game.lottery.persistence.LockTimeouts;
import com.game.lottery.repository.ClickRepository;
import com.game.lottery.repository.ConversionEventRepository;
import com.game.lottery.repository.ConversionRepository;
import com.game.lottery.repository.OfferwallIdentityRepository;
import com.game.lottery.service.conversion.ConversionHistoryRecorder.Change;
import com.game.lottery.service.conversion.ConversionStateResolver.Resolution;
import com.game.lottery.service.gamification.BonusService;
import com.game.lottery.service.gamification.RewardBonus;
import com.game.lottery.service.ledger.ConversionLedgerOps;
import com.game.lottery.service.ledger.PointsAccountService;
import com.game.lottery.service.ledger.RewardCalculator;
import com.game.lottery.service.postback.adapter.ParsedPostback;
import com.game.lottery.service.postback.adapter.PostbackOutcome;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Applies a verified, parsed postback inside the caller's transaction (spec 7.6.1): advisory lock per conversion
 * reference, dedup by provider event key, then either a new conversion (CREDIT) or an event handed to the
 * {@link ConversionStateResolver} (REVERSAL / REINSTATEMENT).
 */
@Slf4j
@Service
public class ConversionService {

    static final String UNKNOWN_USER_METRIC = "postback.unknown_user";
    static final String CREDIT_DESCRIPTION = "Offer reward";
    static final String REASON_QUARANTINED = "network quarantined";
    static final String REASON_PAYOUT_CAP = "payout above network cap";
    static final String REASON_CURRENCY = "currency not configured";
    static final String REASON_CLICK_CAP = "click conversion cap reached";
    static final String REASON_USER_CAP = "user offer cap reached";
    static final String REASON_REVERSED_BEFORE_CREDIT = "reversed before credit";
    static final String REASON_CREDITED = "postback credit";
    private static final Set<ConversionStatus> NOT_COUNTED = EnumSet.of(ConversionStatus.REVERSED,
            ConversionStatus.REJECTED);
    private static final Pattern EXTERNAL_UID = Pattern.compile("^[A-Za-z0-9]{22}$");
    private static final long CURRENCY_MISMATCH_TOLERANCE = 1;

    private final LockTimeouts lockTimeouts;
    private final ConversionLocks conversionLocks;
    private final ConversionRepository conversionRepository;
    private final ConversionEventRepository eventRepository;
    private final OfferwallIdentityRepository identityRepository;
    private final ClickRepository clickRepository;
    private final RewardCalculator rewardCalculator;
    private final BonusService bonusService;
    private final PointsAccountService pointsAccountService;
    private final ConversionLedgerOps ledgerOps;
    private final ConversionHistoryRecorder historyRecorder;
    private final ConversionStateResolver stateResolver;
    private final ConversionsProperties conversionsProperties;
    private final ClicksProperties clicksProperties;
    private final PointsProperties pointsProperties;
    private final MeterRegistry meterRegistry;

    /** Outcome of an apply, the conversion it concerns (if any) and a diagnostic message for the raw log. */
    public record ApplyResult(PostbackOutcome outcome, UUID conversionId, String message) {
    }

    public ConversionService(LockTimeouts lockTimeouts, ConversionLocks conversionLocks,
            ConversionRepository conversionRepository, ConversionEventRepository eventRepository,
            OfferwallIdentityRepository identityRepository, ClickRepository clickRepository,
            RewardCalculator rewardCalculator, BonusService bonusService, PointsAccountService pointsAccountService,
            ConversionLedgerOps ledgerOps, ConversionHistoryRecorder historyRecorder,
            ConversionStateResolver stateResolver, ConversionsProperties conversionsProperties,
            ClicksProperties clicksProperties, PointsProperties pointsProperties,
            ObjectProvider<MeterRegistry> meterRegistry) {
        this.lockTimeouts = lockTimeouts;
        this.conversionLocks = conversionLocks;
        this.conversionRepository = conversionRepository;
        this.eventRepository = eventRepository;
        this.identityRepository = identityRepository;
        this.clickRepository = clickRepository;
        this.rewardCalculator = rewardCalculator;
        this.bonusService = bonusService;
        this.pointsAccountService = pointsAccountService;
        this.ledgerOps = ledgerOps;
        this.historyRecorder = historyRecorder;
        this.stateResolver = stateResolver;
        this.conversionsProperties = conversionsProperties;
        this.clicksProperties = clicksProperties;
        this.pointsProperties = pointsProperties;
        this.meterRegistry = meterRegistry.getIfAvailable(() -> Metrics.globalRegistry);
    }

    /**
     * Applies a CREDIT, REVERSAL or REINSTATEMENT postback. Must run in the apply transaction; integrity errors
     * propagate to the caller, which maps them to outcomes (spec 7.6 step 12).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public ApplyResult apply(AdvertiserNetwork network, ParsedPostback parsed, UUID postbackEventId, Instant now) {
        lockTimeouts.apply();
        conversionLocks.lockReference(network.getId(), parsed.conversionRef());

        Optional<ConversionEvent> existing = eventRepository.findByNetworkIdAndProviderEventKey(network.getId(),
                parsed.providerEventKey());
        if (existing.isPresent()) {
            warnOnDifferentType(network, parsed, existing.get());
            return new ApplyResult(PostbackOutcome.DUPLICATE,
                    conversionRepository.findIdByNetworkIdAndExternalTxnId(network.getId(), parsed.conversionRef())
                            .orElse(null), "duplicate event " + parsed.providerEventKey());
        }
        return switch (parsed.kind()) {
            case CREDIT -> credit(network, parsed, postbackEventId, now);
            case REVERSAL, REINSTATEMENT -> event(network, parsed, postbackEventId, now);
            case IGNORE, NEEDS_REVIEW -> throw new InternalInvariantException("Kind is not applied: " + parsed.kind());
        };
    }

    private ApplyResult credit(AdvertiserNetwork network, ParsedPostback parsed, UUID postbackEventId,
            Instant now) {
        String ref = parsed.conversionRef();
        UUID userId;
        Click click = null;
        Offer offer = null;
        if (network.getAdapterType() == NetworkAdapterType.BITLABS) {
            Optional<UUID> resolved = resolveOfferwallUser(network, parsed.userRef());
            if (resolved.isEmpty()) {
                meterRegistry.counter(UNKNOWN_USER_METRIC).increment();
                log.error("Postback for unknown offerwall uid networkId={} ref={}", network.getId(), ref);
                return new ApplyResult(PostbackOutcome.UNKNOWN_USER, null, "unknown uid");
            }
            userId = resolved.get();
        } else {
            if (parsed.clickId() == null) {
                return new ApplyResult(PostbackOutcome.UNKNOWN_CLICK, null, "missing or invalid click id");
            }
            Optional<Click> plain = clickRepository.findById(parsed.clickId());
            if (plain.isEmpty()) {
                return new ApplyResult(PostbackOutcome.UNKNOWN_CLICK, null, "click not found");
            }
            Offer clickOffer = plain.get().getOffer();
            if (clickOffer.getMaxConversionsPerUser() != null) {
                conversionLocks.lockOfferUser(clickOffer.getId(), plain.get().getUserId());
            }
            click = clickRepository.findByIdForUpdate(parsed.clickId()).orElseThrow(() ->
                    // Clicks are never deleted, and the plain read above found it in this transaction
                    new InternalInvariantException("Click vanished while locking clickId=" + parsed.clickId()));
            if (!click.getNetwork().getId().equals(network.getId())) {
                log.warn("Postback click belongs to another network networkId={} clickId={}", network.getId(),
                        click.getClickId());
                return new ApplyResult(PostbackOutcome.UNKNOWN_CLICK, null, "click belongs to another network");
            }
            Instant attributionStart = now.minus(Duration.ofDays(clicksProperties.getAttributionWindowDays()));
            if (click.getCreatedAt().isBefore(attributionStart)) {
                log.warn("Postback click outside the attribution window clickId={} clickedAt={}", click.getClickId(),
                        click.getCreatedAt());
            }
            offer = click.getOffer();
            userId = click.getUserId();
        }
        MDC.put("userId", userId.toString());

        if (conversionRepository.existsByNetworkIdAndExternalTxnId(network.getId(), ref)) {
            return new ApplyResult(PostbackOutcome.DUPLICATE,
                    conversionRepository.findIdByNetworkIdAndExternalTxnId(network.getId(), ref).orElse(null),
                    "conversion exists");
        }

        BigDecimal payout = parsed.payoutAmount() != null ? parsed.payoutAmount()
                : offer != null ? offer.getPayout() : null;
        if (payout == null || payout.signum() <= 0) {
            return new ApplyResult(PostbackOutcome.INVALID_REQUEST, null, "missing or non-positive payout");
        }
        String currency = parsed.payoutCurrency() != null ? parsed.payoutCurrency() : network.getPayoutCurrency();

        String reviewReason = null;
        long points = 0;
        boolean currencyConfigured = true;
        try {
            points = rewardCalculator.rewardPoints(payout, currency, network.getPlatformMargin());
        } catch (CurrencyNotConfiguredException ex) {
            currencyConfigured = false;
        } catch (ArithmeticException ex) {
            return new ApplyResult(PostbackOutcome.INVALID_REQUEST, null, "payout out of range");
        }
        if (offer != null) {
            points = Math.min(points, offer.getRewardPoints());
        }
        if (network.getPostbackMode() == NetworkPostbackMode.QUARANTINE) {
            reviewReason = REASON_QUARANTINED;
        } else if (exceedsPayoutCap(network, payout, currency)) {
            reviewReason = REASON_PAYOUT_CAP;
        } else if (!currencyConfigured) {
            reviewReason = REASON_CURRENCY;
        } else if (click != null
                && conversionRepository.countByClickIdAndStatusNotIn(click.getClickId(), NOT_COUNTED)
                        >= offer.getMaxConversionsPerClick()) {
            reviewReason = REASON_CLICK_CAP;
        } else if (offer != null && offer.getMaxConversionsPerUser() != null
                && conversionRepository.countByUserIdAndOfferIdAndStatusNotIn(userId, offer.getId(), NOT_COUNTED)
                        >= offer.getMaxConversionsPerUser()) {
            reviewReason = REASON_USER_CAP;
        }
        warnOnCurrencyMismatch(network, parsed, points, currencyConfigured);
        RewardBonus bonus = bonusService.bonusFor(userId, now);
        long bonusPoints = bonus.pointsOn(points);

        int holdDays = HoldPeriods.holdDays(network.getHoldDays(), parsed.recommendedHoldDays(),
                conversionsProperties.getMaxHoldDays());
        ConversionEvent creditEvent = eventRepository.save(ConversionEvent.builder()
                .networkId(network.getId())
                .providerEventKey(parsed.providerEventKey())
                .conversionRef(ref)
                .kind(ConversionEventKind.CREDIT)
                .source(ConversionEventSource.POSTBACK)
                .signedAmount(payout)
                .rawType(parsed.rawType())
                .postbackEventId(postbackEventId)
                .receivedAt(now)
                .build());

        Conversion conversion = Conversion.builder()
                .network(network)
                .userId(userId)
                .offer(offer)
                .clickId(click == null ? null : click.getClickId())
                .externalTxnId(ref)
                .externalOfferId(offer != null ? offer.getExternalId() : parsed.externalOfferId())
                .offerName(offer != null ? offer.getTitle() : null)
                .payoutAmount(payout)
                .payoutCurrency(currency)
                .marginApplied(network.getPlatformMargin())
                .rewardPoints(points + bonusPoints)
                .bonusRate(bonus.rate())
                .bonusPoints(bonusPoints)
                .levelAtCredit(bonus.level())
                .streakAtCredit(bonus.streakDays())
                .holdUntil(now.plus(Duration.ofDays(holdDays)))
                .build();

        if (reviewReason != null) {
            conversion.setStatus(ConversionStatus.UNDER_REVIEW);
            conversion.setReviewReason(reviewReason);
            conversion = conversionRepository.save(conversion);
            historyRecorder.record(conversion, new Change(null, reviewReason, creditEvent.getId(), null, null), now);
            log.info("Conversion created for review conversionId={} userId={} reason={}", conversion.getId(),
                    userId, reviewReason);
            return applied(conversion);
        }

        List<ConversionEvent> earlier = eventRepository.findByNetworkIdAndConversionRefOrderByReceivedAtAscIdAsc(
                network.getId(), ref).stream().filter(e -> !e.getId().equals(creditEvent.getId())).toList();
        int net = 1;
        boolean mismatch = false;
        for (ConversionEvent e : earlier) {
            if (!ConversionStateResolver.matching(e, payout)) {
                mismatch = true;
            } else if (e.getKind() == ConversionEventKind.REINSTATEMENT) {
                net++;
            } else if (e.getKind() == ConversionEventKind.REVERSAL) {
                net--;
            }
        }
        if (net <= 0) {
            conversion.setStatus(ConversionStatus.REVERSED);
            conversion.setReversedAt(now);
            conversion.setReversalReason(REASON_REVERSED_BEFORE_CREDIT);
            conversion = conversionRepository.save(conversion);
            if (mismatch) {
                log.error("reconciliation amount mismatch on reversed conversion conversionId={}",
                        conversion.getId());
            }
            historyRecorder.record(conversion, new Change(null, REASON_REVERSED_BEFORE_CREDIT, creditEvent.getId(),
                    null, null), now);
            log.info("Conversion created reversed (reversal arrived first) conversionId={} userId={}",
                    conversion.getId(), userId);
            return applied(conversion);
        }

        conversion.setStatus(ConversionStatus.PENDING);
        if (mismatch) {
            conversion.setReviewRequired(true);
            conversion.setReviewReason(ConversionStateResolver.REASON_MISMATCH);
            meterRegistry.counter(ConversionStateResolver.REVIEW_FLAGGED_METRIC).increment();
            log.error("Conversion flagged for review: reconciliation amount mismatch before credit ref={}", ref);
        }
        conversion = conversionRepository.save(conversion);
        pointsAccountService.ensureUserAccounts(userId);
        UUID txnId = ledgerOps.postPendingCredit(conversion, CREDIT_DESCRIPTION, null).orElse(null);
        historyRecorder.record(conversion, new Change(null, mismatch ? ConversionStateResolver.REASON_MISMATCH
                : REASON_CREDITED, creditEvent.getId(), txnId, null), now);
        log.info("Conversion credited conversionId={} userId={} points={} bonusPoints={} level={} streak={}"
                + " holdUntil={}", conversion.getId(), userId, conversion.getRewardPoints(), bonusPoints,
                bonus.level(), bonus.streakDays(), conversion.getHoldUntil());
        return applied(conversion);
    }

    private ApplyResult event(AdvertiserNetwork network, ParsedPostback parsed, UUID postbackEventId, Instant now) {
        ConversionEvent event = eventRepository.save(ConversionEvent.builder()
                .networkId(network.getId())
                .providerEventKey(parsed.providerEventKey())
                .conversionRef(parsed.conversionRef())
                .kind(parsed.kind() == PostbackEventKind.REVERSAL ? ConversionEventKind.REVERSAL
                        : ConversionEventKind.REINSTATEMENT)
                .source(ConversionEventSource.POSTBACK)
                .signedAmount(parsed.payoutAmount())
                .rawType(parsed.rawType())
                .postbackEventId(postbackEventId)
                .receivedAt(now)
                .build());
        Resolution resolution = stateResolver.resolve(network, parsed.conversionRef(), now, null, null,
                event.getId());
        if (resolution.result() == ConversionStateResolver.Result.UNMATCHED) {
            log.info("Postback event recorded without conversion networkId={} ref={} kind={}", network.getId(),
                    parsed.conversionRef(), parsed.kind());
            return new ApplyResult(PostbackOutcome.UNMATCHED, null, "no conversion yet");
        }
        String note = switch (resolution.result()) {
            case NEEDS_REVIEW -> ConversionStateResolver.REASON_MISMATCH;
            case REINSTATED_FOR_REVIEW -> ConversionStateResolver.REASON_QUARANTINE_REINSTATEMENT;
            default -> null;
        };
        return new ApplyResult(PostbackOutcome.APPLIED, resolution.conversionId(), note);
    }

    private Optional<UUID> resolveOfferwallUser(AdvertiserNetwork network, String uid) {
        if (uid == null || !EXTERNAL_UID.matcher(uid).matches()) {
            return Optional.empty();
        }
        return identityRepository.findByNetworkIdAndExternalUidAndUnlinkedAtIsNull(network.getId(), uid)
                .map(OfferwallIdentity::getUserId);
    }

    private static void warnOnDifferentType(AdvertiserNetwork network, ParsedPostback parsed,
            ConversionEvent existing) {
        if (network.getAdapterType() == NetworkAdapterType.BITLABS && parsed.kind() == PostbackEventKind.CREDIT
                && !Objects.equals(upper(existing.getRawType()), upper(parsed.rawType()))) {
            log.warn("bitlabs duplicate tx with different type ref={} existing={} received={}",
                    parsed.conversionRef(), existing.getRawType(), parsed.rawType());
        }
    }

    /**
     * Spec 7.6.1 step 2.4, compared in the cap's unit: {@code max_payout_per_conversion} is in the network's payout
     * currency, so a payout in another currency is compared through the configured points rates (gross points,
     * {@code payout × rate(currency)} vs {@code cap × rate(network currency)}). A payout currency without a rate is
     * left to the "currency not configured" review; a missing rate for the network's own currency counts as above
     * the cap, because the cap cannot be checked.
     */
    private boolean exceedsPayoutCap(AdvertiserNetwork network, BigDecimal payout, String currency) {
        BigDecimal cap = network.getMaxPayoutPerConversion();
        if (currency.equals(network.getPayoutCurrency())) {
            return payout.compareTo(cap) > 0;
        }
        Long payoutRate = pointsProperties.getPointsPerUnit().get(currency);
        if (payoutRate == null) {
            return false;
        }
        Long capRate = pointsProperties.getPointsPerUnit().get(network.getPayoutCurrency());
        if (capRate == null) {
            log.warn("No points rate for the network currency, payout cap not checkable networkId={} currency={}",
                    network.getId(), network.getPayoutCurrency());
            return true;
        }
        return payout.multiply(BigDecimal.valueOf(payoutRate))
                .compareTo(cap.multiply(BigDecimal.valueOf(capRate))) > 0;
    }

    private static void warnOnCurrencyMismatch(AdvertiserNetwork network, ParsedPostback parsed, long points,
            boolean currencyConfigured) {
        if (network.getAdapterType() != NetworkAdapterType.BITLABS || parsed.networkRewardValue() == null
                || !currencyConfigured) {
            return;
        }
        BigDecimal diff = parsed.networkRewardValue().subtract(BigDecimal.valueOf(points)).abs();
        if (diff.compareTo(BigDecimal.valueOf(CURRENCY_MISMATCH_TOLERANCE)) > 0) {
            log.warn("bitlabs currency mismatch ref={} computedPoints={} val={}", parsed.conversionRef(), points,
                    parsed.networkRewardValue());
        }
    }

    private static String upper(String value) {
        return value == null ? null : value.toUpperCase(Locale.ROOT);
    }

    private static ApplyResult applied(Conversion conversion) {
        MDC.put("conversionId", conversion.getId().toString());
        return new ApplyResult(PostbackOutcome.APPLIED, conversion.getId(), null);
    }
}
