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
import com.game.lottery.enums.UserLevel;
import com.game.lottery.exception.CurrencyNotConfiguredException;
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
import com.game.lottery.repository.ConversionStatusHistoryRepository;
import com.game.lottery.repository.OfferwallIdentityRepository;
import com.game.lottery.service.conversion.ConversionService.ApplyResult;
import com.game.lottery.service.conversion.ConversionStateResolver.Resolution;
import com.game.lottery.service.conversion.ConversionStateResolver.Result;
import com.game.lottery.service.gamification.BonusService;
import com.game.lottery.service.gamification.RewardBonus;
import com.game.lottery.service.ledger.ConversionLedgerOps;
import com.game.lottery.service.ledger.PointsAccountService;
import com.game.lottery.service.ledger.RewardCalculator;
import com.game.lottery.service.postback.adapter.ParsedPostback;
import com.game.lottery.service.postback.adapter.PostbackOutcome;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class ConversionServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");
    private static final String UID = "4fK9a0b1c2d3e4f5g6h7i8";
    private static final BigDecimal MARGIN = new BigDecimal("0.3000");

    @Mock
    private LockTimeouts lockTimeouts;
    @Mock
    private ConversionLocks conversionLocks;
    @Mock
    private ConversionRepository conversionRepository;
    @Mock
    private ConversionEventRepository eventRepository;
    @Mock
    private OfferwallIdentityRepository identityRepository;
    @Mock
    private ClickRepository clickRepository;
    @Mock
    private RewardCalculator rewardCalculator;
    @Mock
    private BonusService bonusService;
    @Mock
    private PointsAccountService pointsAccountService;
    @Mock
    private ConversionLedgerOps ledgerOps;
    @Mock
    private ConversionStatusHistoryRepository historyRepository;
    @Mock
    private ConversionStateResolver stateResolver;
    @Mock
    private ObjectProvider<MeterRegistry> meterRegistryProvider;

    private final MeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final List<ConversionEvent> savedEvents = new ArrayList<>();
    private final UUID userId = UUID.randomUUID();
    private final UUID postbackEventId = UUID.randomUUID();
    private AdvertiserNetwork bitlabs;
    private AdvertiserNetwork generic;
    private ConversionService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        given(meterRegistryProvider.getIfAvailable(any(Supplier.class))).willReturn(meterRegistry);
        bitlabs = network(NetworkAdapterType.BITLABS);
        generic = network(NetworkAdapterType.GENERIC);
        service = new ConversionService(lockTimeouts, conversionLocks, conversionRepository, eventRepository,
                identityRepository, clickRepository, rewardCalculator, bonusService, pointsAccountService,
                ledgerOps, new ConversionHistoryRecorder(historyRepository), stateResolver, new ConversionsProperties(),
                new ClicksProperties(), pointsProperties(), meterRegistryProvider);
        lenient().when(eventRepository.findByNetworkIdAndProviderEventKey(any(), anyString()))
                .thenReturn(Optional.empty());
        lenient().when(eventRepository.save(any())).thenAnswer(inv -> {
            ConversionEvent event = inv.getArgument(0);
            ReflectionTestUtils.setField(event, "id", UUID.randomUUID());
            savedEvents.add(event);
            return event;
        });
        lenient().when(eventRepository.findByNetworkIdAndConversionRefOrderByReceivedAtAscIdAsc(any(), anyString()))
                .thenAnswer(inv -> new ArrayList<>(savedEvents));
        lenient().when(conversionRepository.save(any())).thenAnswer(inv -> {
            Conversion conversion = inv.getArgument(0);
            if (conversion.getId() == null) {
                conversion.setId(UUID.randomUUID());
            }
            return conversion;
        });
        lenient().when(historyRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(identityRepository.findByNetworkIdAndExternalUidAndUnlinkedAtIsNull(bitlabs.getId(), UID))
                .thenReturn(Optional.of(OfferwallIdentity.builder().userId(userId).externalUid(UID).build()));
        lenient().when(rewardCalculator.rewardPoints(any(), eq("USD"), eq(MARGIN))).thenReturn(700L);
        lenient().when(ledgerOps.postPendingCredit(any(), anyString(), any()))
                .thenReturn(Optional.of(UUID.randomUUID()));
        lenient().when(bonusService.bonusFor(any(), any()))
                .thenReturn(new RewardBonus(UserLevel.BRONZE, 0, BigDecimal.ZERO));
    }

    @Test
    void apply_shouldAddBonusToRewardAndStoreItsSource_whenUserHasLevelAndStreak() {
        given(bonusService.bonusFor(userId, NOW))
                .willReturn(new RewardBonus(UserLevel.SILVER, 8, new BigDecimal("0.04")));

        service.apply(bitlabs, bitlabsCredit("tx1", "1.0000", null), postbackEventId, NOW);

        Conversion conversion = savedConversion();
        assertThat(conversion.getRewardPoints()).isEqualTo(728);
        assertThat(conversion.getBonusPoints()).isEqualTo(28);
        assertThat(conversion.getBonusRate()).isEqualByComparingTo("0.04");
        assertThat(conversion.getLevelAtCredit()).isEqualTo(UserLevel.SILVER);
        assertThat(conversion.getStreakAtCredit()).isEqualTo(8);
    }

    @Test
    void apply_shouldStoreBonusForTheReview_whenNetworkQuarantined() {
        bitlabs.setPostbackMode(NetworkPostbackMode.QUARANTINE);
        given(bonusService.bonusFor(userId, NOW))
                .willReturn(new RewardBonus(UserLevel.GOLD, 0, new BigDecimal("0.05")));

        service.apply(bitlabs, bitlabsCredit("tx1", "1.0000", null), postbackEventId, NOW);

        assertThat(savedConversion().getBonusRate()).isEqualByComparingTo("0.05");
        assertThat(savedConversion().getBonusPoints()).isEqualTo(35);
        verifyNoInteractions(ledgerOps);
    }

    @Test
    void apply_shouldLockReferenceBeforeDedup_andReturnDuplicate_whenEventKeyExists() {
        given(eventRepository.findByNetworkIdAndProviderEventKey(bitlabs.getId(), "CREDIT:tx1"))
                .willReturn(Optional.of(ConversionEvent.builder().rawType("COMPLETE").build()));

        ApplyResult result = service.apply(bitlabs, bitlabsCredit("tx1", "1.0000", null), postbackEventId, NOW);

        assertThat(result.outcome()).isEqualTo(PostbackOutcome.DUPLICATE);
        InOrder order = inOrder(lockTimeouts, conversionLocks, eventRepository);
        order.verify(lockTimeouts).apply();
        order.verify(conversionLocks).lockReference(bitlabs.getId(), "tx1");
        order.verify(eventRepository).findByNetworkIdAndProviderEventKey(bitlabs.getId(), "CREDIT:tx1");
        verify(conversionRepository, never()).save(any());
        verifyNoInteractions(ledgerOps);
    }

    @Test
    void apply_shouldCreatePendingConversionAndPostL1_whenBitLabsCredit() {
        ApplyResult result = service.apply(bitlabs, bitlabsCredit("tx1", "1.0000", null), postbackEventId, NOW);

        assertThat(result.outcome()).isEqualTo(PostbackOutcome.APPLIED);
        Conversion conversion = savedConversion();
        assertThat(result.conversionId()).isEqualTo(conversion.getId());
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(conversion.getUserId()).isEqualTo(userId);
        assertThat(conversion.getExternalTxnId()).isEqualTo("tx1");
        assertThat(conversion.getRewardPoints()).isEqualTo(700);
        assertThat(conversion.getMarginApplied()).isEqualByComparingTo(MARGIN);
        assertThat(conversion.getPayoutCurrency()).isEqualTo("USD");
        assertThat(conversion.getHoldUntil()).isEqualTo(NOW.plus(Duration.ofDays(30)));
        assertThat(conversion.getOfferName()).isNull();
        assertThat(conversion.getExternalOfferId()).isEqualTo("offer-9");
        verify(pointsAccountService).ensureUserAccounts(userId);
        verify(ledgerOps).postPendingCredit(conversion, "Offer reward", null);
        ConversionEvent event = savedEvents.get(0);
        assertThat(event.getKind()).isEqualTo(ConversionEventKind.CREDIT);
        assertThat(event.getSource()).isEqualTo(ConversionEventSource.POSTBACK);
        assertThat(event.getSignedAmount()).isEqualByComparingTo("1.0000");
        assertThat(event.getPostbackEventId()).isEqualTo(postbackEventId);
        assertThat(event.getReceivedAt()).isEqualTo(NOW);
        verify(historyRepository).save(any());
    }

    @Test
    void apply_shouldUseRecommendedHoldCappedAtMax_whenDelayGiven() {
        service.apply(bitlabs, bitlabsCredit("tx1", "1.0000", 45), postbackEventId, NOW);
        assertThat(savedConversion().getHoldUntil()).isEqualTo(NOW.plus(Duration.ofDays(45)));
    }

    @Test
    void apply_shouldCapRecommendedHold_whenDelayAboveMax() {
        service.apply(bitlabs, bitlabsCredit("tx1", "1.0000", 400), postbackEventId, NOW);
        assertThat(savedConversion().getHoldUntil()).isEqualTo(NOW.plus(Duration.ofDays(180)));
    }

    @Test
    void apply_shouldReturnUnknownUser_whenUidUnknownOrMalformed() {
        ParsedPostback unknown = new ParsedPostback(PostbackEventKind.CREDIT, "CREDIT:tx1", "tx1",
                "zzzzzzzzzzzzzzzzzzzzzz", null, new BigDecimal("1.0000"), "USD", null, null, null, null, null);
        given(identityRepository.findByNetworkIdAndExternalUidAndUnlinkedAtIsNull(bitlabs.getId(),
                "zzzzzzzzzzzzzzzzzzzzzz")).willReturn(Optional.empty());

        assertThat(service.apply(bitlabs, unknown, postbackEventId, NOW).outcome())
                .isEqualTo(PostbackOutcome.UNKNOWN_USER);

        ParsedPostback malformed = new ParsedPostback(PostbackEventKind.CREDIT, "CREDIT:tx2", "tx2", "bad uid",
                null, new BigDecimal("1.0000"), "USD", null, null, null, null, null);
        assertThat(service.apply(bitlabs, malformed, postbackEventId, NOW).outcome())
                .isEqualTo(PostbackOutcome.UNKNOWN_USER);
        verify(identityRepository, never()).findByNetworkIdAndExternalUidAndUnlinkedAtIsNull(any(), eq("bad uid"));
        assertThat(meterRegistry.counter(ConversionService.UNKNOWN_USER_METRIC).count()).isEqualTo(2);
        assertThat(savedEvents).isEmpty();
        verify(conversionRepository, never()).save(any());
    }

    @Test
    void apply_shouldReturnDuplicate_whenConversionExists() {
        given(conversionRepository.existsByNetworkIdAndExternalTxnId(bitlabs.getId(), "tx1")).willReturn(true);

        assertThat(service.apply(bitlabs, bitlabsCredit("tx1", "1.0000", null), postbackEventId, NOW).outcome())
                .isEqualTo(PostbackOutcome.DUPLICATE);
        assertThat(savedEvents).isEmpty();
    }

    @Test
    void apply_shouldCreateUnderReviewWithoutLedger_whenNetworkQuarantined() {
        bitlabs.setPostbackMode(NetworkPostbackMode.QUARANTINE);

        service.apply(bitlabs, bitlabsCredit("tx1", "1.0000", null), postbackEventId, NOW);

        Conversion conversion = savedConversion();
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.UNDER_REVIEW);
        assertThat(conversion.getReviewReason()).isEqualTo("network quarantined");
        assertThat(conversion.isReviewRequired()).isFalse();
        verifyNoInteractions(ledgerOps);
    }

    @Test
    void apply_shouldCreateUnderReview_whenPayoutAboveNetworkCap() {
        service.apply(bitlabs, bitlabsCredit("tx1", "20.0001", null), postbackEventId, NOW);

        assertThat(savedConversion().getReviewReason()).isEqualTo("payout above network cap");
        verifyNoInteractions(ledgerOps);
    }

    @Test
    void apply_shouldApplyCapInTheNetworkCurrency_whenPostbackPaysInAnotherCurrency() {
        // 19 EUR = 20 520 gross points > the 20 USD cap (20 000 gross points); a raw compare would pass it
        service.apply(bitlabs, creditIn("tx-eur", "19.0000", "EUR"), postbackEventId, NOW);

        assertThat(savedConversion().getStatus()).isEqualTo(ConversionStatus.UNDER_REVIEW);
        assertThat(savedConversion().getReviewReason()).isEqualTo("payout above network cap");
        verifyNoInteractions(ledgerOps);
    }

    @Test
    void apply_shouldNotCap_whenForeignPayoutIsBelowTheCapAfterConversion() {
        // 30 PLN = 7 500 gross points < 20 000; a raw compare (30 > 20) would send it to review
        service.apply(bitlabs, creditIn("tx-pln", "30.0000", "PLN"), postbackEventId, NOW);

        assertThat(savedConversion().getStatus()).isEqualTo(ConversionStatus.PENDING);
        verify(ledgerOps).postPendingCredit(any(), anyString(), any());
    }

    @Test
    void apply_shouldTreatAsAboveCap_whenTheNetworkCurrencyRateIsMissing() {
        bitlabs.setPayoutCurrency("CHF");

        service.apply(bitlabs, creditIn("tx-chf", "1.0000", "USD"), postbackEventId, NOW);

        assertThat(savedConversion().getReviewReason()).isEqualTo("payout above network cap");
        verifyNoInteractions(ledgerOps);
    }

    @Test
    void apply_shouldCreateUnderReviewWithZeroPoints_whenCurrencyNotConfigured() {
        given(rewardCalculator.rewardPoints(any(), eq("XYZ"), eq(MARGIN)))
                .willThrow(new CurrencyNotConfiguredException("XYZ"));
        ParsedPostback parsed = new ParsedPostback(PostbackEventKind.CREDIT, "CREDIT:tx1", "tx1", UID, null,
                new BigDecimal("1.0000"), "XYZ", null, null, null, null, null);

        assertThat(service.apply(bitlabs, parsed, postbackEventId, NOW).outcome())
                .isEqualTo(PostbackOutcome.APPLIED);
        Conversion conversion = savedConversion();
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.UNDER_REVIEW);
        assertThat(conversion.getReviewReason()).isEqualTo("currency not configured");
        assertThat(conversion.getRewardPoints()).isZero();
        verifyNoInteractions(ledgerOps);
    }

    @Test
    void apply_shouldCreateReversedWithoutLedger_whenReversalArrivedBeforeCredit() {
        savedEvents.add(ConversionEvent.builder().id(UUID.randomUUID()).kind(ConversionEventKind.REVERSAL)
                .source(ConversionEventSource.POSTBACK).signedAmount(new BigDecimal("-1.0000"))
                .receivedAt(NOW.minusSeconds(5)).build());

        service.apply(bitlabs, bitlabsCredit("tx1", "1.0000", null), postbackEventId, NOW);

        Conversion conversion = savedConversion();
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.REVERSED);
        assertThat(conversion.getReversalReason()).isEqualTo("reversed before credit");
        assertThat(conversion.getReversedAt()).isEqualTo(NOW);
        verifyNoInteractions(ledgerOps);
    }

    @Test
    void apply_shouldCreatePending_whenReversalAndReinstatementArrivedBeforeCredit() {
        savedEvents.add(ConversionEvent.builder().id(UUID.randomUUID()).kind(ConversionEventKind.REVERSAL)
                .source(ConversionEventSource.POSTBACK).signedAmount(new BigDecimal("-1.0000")).build());
        savedEvents.add(ConversionEvent.builder().id(UUID.randomUUID()).kind(ConversionEventKind.REINSTATEMENT)
                .source(ConversionEventSource.POSTBACK).signedAmount(new BigDecimal("1.0000")).build());

        service.apply(bitlabs, bitlabsCredit("tx1", "1.0000", null), postbackEventId, NOW);

        assertThat(savedConversion().getStatus()).isEqualTo(ConversionStatus.PENDING);
        verify(ledgerOps).postPendingCredit(any(), anyString(), any());
    }

    @Test
    void apply_shouldFlagReview_whenEarlierReconciliationAmountDiffers() {
        savedEvents.add(ConversionEvent.builder().id(UUID.randomUUID()).kind(ConversionEventKind.REVERSAL)
                .source(ConversionEventSource.POSTBACK).signedAmount(new BigDecimal("-0.4000")).build());

        service.apply(bitlabs, bitlabsCredit("tx1", "1.0000", null), postbackEventId, NOW);

        Conversion conversion = savedConversion();
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(conversion.isReviewRequired()).isTrue();
        assertThat(conversion.getReviewReason()).isEqualTo("reconciliation amount mismatch");
        verify(ledgerOps).postPendingCredit(any(), anyString(), any());
    }

    @Test
    void apply_shouldReturnUnknownClick_whenClickMissingNotFoundOrOtherNetwork() {
        ParsedPostback noClick = genericCredit("t1", null, null);
        assertThat(service.apply(generic, noClick, postbackEventId, NOW).outcome())
                .isEqualTo(PostbackOutcome.UNKNOWN_CLICK);

        UUID missing = UUID.randomUUID();
        given(clickRepository.findById(missing)).willReturn(Optional.empty());
        assertThat(service.apply(generic, genericCredit("t2", missing, null), postbackEventId, NOW).outcome())
                .isEqualTo(PostbackOutcome.UNKNOWN_CLICK);

        Click foreign = click(offer(network(NetworkAdapterType.GENERIC), 1, null));
        ApplyResult result = service.apply(generic, genericCredit("t3", foreign.getClickId(), null),
                postbackEventId, NOW);
        assertThat(result.outcome()).isEqualTo(PostbackOutcome.UNKNOWN_CLICK);
        assertThat(result.message()).isEqualTo("click belongs to another network");
        verify(conversionRepository, never()).save(any());
    }

    @Test
    void apply_shouldCapPointsByOfferAndLinkClick_whenGenericCredit() {
        Offer offer = offer(generic, 1, null);
        Click click = click(offer);

        service.apply(generic, genericCredit("t1", click.getClickId(), null), postbackEventId, NOW);

        Conversion conversion = savedConversion();
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(conversion.getRewardPoints()).isEqualTo(500);
        assertThat(conversion.getClickId()).isEqualTo(click.getClickId());
        assertThat(conversion.getOffer()).isSameAs(offer);
        assertThat(conversion.getOfferName()).isEqualTo("Install app");
        assertThat(conversion.getExternalOfferId()).isEqualTo("ext-1");
        assertThat(conversion.getPayoutAmount()).isEqualByComparingTo("2.0000");
        assertThat(conversion.getUserId()).isEqualTo(userId);
        verify(clickRepository).findByIdForUpdate(click.getClickId());
        verify(conversionLocks, never()).lockOfferUser(any(), any());
    }

    @Test
    void apply_shouldCreateUnderReview_whenClickCapReached() {
        Click click = click(offer(generic, 1, null));
        given(conversionRepository.countByClickIdAndStatusNotIn(eq(click.getClickId()), anyCollection()))
                .willReturn(1L);

        service.apply(generic, genericCredit("t2", click.getClickId(), null), postbackEventId, NOW);

        assertThat(savedConversion().getReviewReason()).isEqualTo("click conversion cap reached");
        verifyNoInteractions(ledgerOps);
    }

    @Test
    void apply_shouldTakeOfferUserLockAndReview_whenUserCapReached() {
        Offer offer = offer(generic, 5, 2);
        Click click = click(offer);
        given(conversionRepository.countByUserIdAndOfferIdAndStatusNotIn(eq(userId), eq(offer.getId()),
                anyCollection())).willReturn(2L);

        service.apply(generic, genericCredit("t2", click.getClickId(), new BigDecimal("1.5000")), postbackEventId,
                NOW);

        assertThat(savedConversion().getReviewReason()).isEqualTo("user offer cap reached");
        InOrder order = inOrder(conversionLocks, clickRepository);
        order.verify(conversionLocks).lockOfferUser(offer.getId(), userId);
        order.verify(clickRepository).findByIdForUpdate(click.getClickId());
    }

    @Test
    void apply_shouldReturnUnmatched_whenReversalWithoutConversion() {
        ParsedPostback reversal = new ParsedPostback(PostbackEventKind.REVERSAL, "REVERSAL:rtx1", "tx1", null, null,
                new BigDecimal("-1.0000"), "USD", null, null, null, "RECONCILIATION", null);
        given(stateResolver.resolve(eq(bitlabs), eq("tx1"), eq(NOW), eq(null), eq(null), any()))
                .willReturn(new Resolution(Result.UNMATCHED, null));

        ApplyResult result = service.apply(bitlabs, reversal, postbackEventId, NOW);

        assertThat(result.outcome()).isEqualTo(PostbackOutcome.UNMATCHED);
        ConversionEvent event = savedEvents.get(0);
        assertThat(event.getKind()).isEqualTo(ConversionEventKind.REVERSAL);
        assertThat(event.getConversionRef()).isEqualTo("tx1");
        assertThat(event.getProviderEventKey()).isEqualTo("REVERSAL:rtx1");
        assertThat(event.getSignedAmount()).isEqualByComparingTo("-1.0000");
        verify(conversionLocks).lockReference(bitlabs.getId(), "tx1");
    }

    @Test
    void apply_shouldReturnApplied_whenResolverReverses() {
        UUID conversionId = UUID.randomUUID();
        ParsedPostback reversal = new ParsedPostback(PostbackEventKind.REVERSAL, "REVERSAL:rtx1", "tx1", null, null,
                new BigDecimal("-1.0000"), "USD", null, null, null, null, null);
        given(stateResolver.resolve(eq(bitlabs), eq("tx1"), eq(NOW), eq(null), eq(null), any()))
                .willReturn(new Resolution(Result.REVERSED, conversionId));

        ApplyResult result = service.apply(bitlabs, reversal, postbackEventId, NOW);

        assertThat(result.outcome()).isEqualTo(PostbackOutcome.APPLIED);
        assertThat(result.conversionId()).isEqualTo(conversionId);
    }

    private Conversion savedConversion() {
        ArgumentCaptor<Conversion> captor = ArgumentCaptor.forClass(Conversion.class);
        verify(conversionRepository).save(captor.capture());
        return captor.getValue();
    }

    private static ParsedPostback bitlabsCredit(String tx, String usd, Integer delay) {
        return new ParsedPostback(PostbackEventKind.CREDIT, "CREDIT:" + tx, tx, UID, null, new BigDecimal(usd), "USD",
                new BigDecimal("700"), delay, "offer-9", "COMPLETE", null);
    }

    private static ParsedPostback genericCredit(String txn, UUID clickId, BigDecimal payout) {
        return new ParsedPostback(PostbackEventKind.CREDIT, "CREDIT:" + txn, txn, null, clickId, payout, null, null,
                null, null, "approved", null);
    }

    private Offer offer(AdvertiserNetwork network, int perClick, Integer perUser) {
        return Offer.builder().id(UUID.randomUUID()).network(network).externalId("ext-1").title("Install app")
                .payout(new BigDecimal("2.0000")).rewardPoints(500).maxConversionsPerClick(perClick)
                .maxConversionsPerUser(perUser).build();
    }

    private Click click(Offer offer) {
        Click click = Click.builder().clickId(UUID.randomUUID()).userId(userId).offer(offer)
                .network(offer.getNetwork()).createdAt(NOW.minus(Duration.ofHours(1))).build();
        lenient().when(clickRepository.findById(click.getClickId())).thenReturn(Optional.of(click));
        lenient().when(clickRepository.findByIdForUpdate(click.getClickId())).thenReturn(Optional.of(click));
        return click;
    }

    private static PointsProperties pointsProperties() {
        PointsProperties properties = new PointsProperties();
        properties.setPointsPerUnit(Map.of("USD", 1000L, "EUR", 1080L, "PLN", 250L));
        return properties;
    }

    private static ParsedPostback creditIn(String tx, String amount, String currency) {
        return new ParsedPostback(PostbackEventKind.CREDIT, "CREDIT:" + tx, tx, UID, null, new BigDecimal(amount),
                currency, null, null, null, null, null);
    }

    private static AdvertiserNetwork network(NetworkAdapterType type) {
        return AdvertiserNetwork.builder().id(UUID.randomUUID()).code(type.name().toLowerCase()).adapterType(type)
                .payoutCurrency("USD").platformMargin(MARGIN).holdDays(30)
                .maxPayoutPerConversion(new BigDecimal("20.0000")).postbackMode(NetworkPostbackMode.ACTIVE).build();
    }
}
