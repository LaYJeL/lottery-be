package com.game.lottery.service.conversion;

import com.game.lottery.config.ConversionsProperties;
import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.model.Conversion;
import com.game.lottery.model.ConversionStatusHistory;
import com.game.lottery.persistence.LockTimeouts;
import com.game.lottery.repository.ConversionRepository;
import com.game.lottery.repository.ConversionStatusHistoryRepository;
import com.game.lottery.service.conversion.ConversionHoldReleaseService.DueRow;
import com.game.lottery.service.conversion.ConversionHoldReleaseService.ReleaseRunResult;
import com.game.lottery.service.ledger.ConversionLedgerOps;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class ConversionHoldReleaseServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");

    @Mock
    private ConversionRepository conversionRepository;
    @Mock
    private ConversionLedgerOps ledgerOps;
    @Mock
    private ConversionStatusHistoryRepository historyRepository;
    @Mock
    private LockTimeouts lockTimeouts;
    @Mock
    private NamedParameterJdbcTemplate jdbcTemplate;
    @Mock
    private PlatformTransactionManager transactionManager;
    @Mock
    private ObjectProvider<MeterRegistry> meterRegistryProvider;

    private final MeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final ConversionsProperties properties = new ConversionsProperties();
    private final Map<UUID, Conversion> conversions = new HashMap<>();
    /** Batches returned by successive keyset queries, and the parameters each query received. */
    private final List<List<DueRow>> batches = new ArrayList<>();
    private final List<Map<String, Object>> queryParams = new ArrayList<>();
    private final AdvertiserNetwork network = AdvertiserNetwork.builder().id(UUID.randomUUID()).build();
    private ConversionHoldReleaseService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        given(meterRegistryProvider.getIfAvailable(any(Supplier.class))).willReturn(meterRegistry);
        lenient().when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        lenient().when(jdbcTemplate.query(anyString(), anyMap(), any(RowMapper.class))).thenAnswer(inv -> {
            queryParams.add(new HashMap<>(inv.getArgument(1, Map.class)));
            return batches.isEmpty() ? List.of() : batches.remove(0);
        });
        lenient().when(jdbcTemplate.queryForObject(anyString(), anyMap(), eq(Long.class))).thenReturn(3L);
        lenient().when(conversionRepository.findByIdForUpdate(any()))
                .thenAnswer(inv -> Optional.ofNullable(conversions.get(inv.getArgument(0, UUID.class))));
        lenient().when(conversionRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(historyRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        service = new ConversionHoldReleaseService(conversionRepository, ledgerOps,
                new ConversionHistoryRecorder(historyRepository), lockTimeouts, properties, jdbcTemplate,
                transactionManager, meterRegistryProvider);
    }

    @Test
    void releaseDue_shouldApproveDuePendingConversionWithL2() {
        Conversion due = pending(NOW.minus(Duration.ofMinutes(1)));
        UUID txnId = UUID.randomUUID();
        given(ledgerOps.postRelease(due, ConversionHoldReleaseService.RELEASE_DESCRIPTION, null))
                .willReturn(Optional.of(txnId));
        batches.add(List.of(row(due)));

        ReleaseRunResult result = service.releaseDue(NOW);

        assertThat(result.released()).isEqualTo(1);
        assertThat(result.failed()).isZero();
        assertThat(due.getStatus()).isEqualTo(ConversionStatus.APPROVED);
        assertThat(due.getApprovedAt()).isEqualTo(NOW);
        assertThat(due.getReleaseAttempts()).isZero();
        verify(lockTimeouts).apply();
        ArgumentCaptor<ConversionStatusHistory> history = ArgumentCaptor.forClass(ConversionStatusHistory.class);
        verify(historyRepository).save(history.capture());
        assertThat(history.getValue().getFromStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(history.getValue().getToStatus()).isEqualTo(ConversionStatus.APPROVED);
        assertThat(history.getValue().getPointsTransactionId()).isEqualTo(txnId);
        assertThat(meterRegistry.counter(ConversionHoldReleaseService.SUCCESS_METRIC).count()).isEqualTo(1);
        assertThat(queryParams.get(0)).containsEntry("lastHoldUntil", "-infinity")
                .containsEntry("lastId", "00000000-0000-0000-0000-000000000000");
    }

    @Test
    void releaseDue_shouldSkip_whenStateChangedUnderLock() {
        Conversion flagged = pending(NOW.minus(Duration.ofMinutes(1)));
        flagged.setReviewRequired(true);
        Conversion reversed = pending(NOW.minus(Duration.ofMinutes(1)));
        reversed.setStatus(ConversionStatus.REVERSED);
        Conversion notDue = pending(NOW.plus(Duration.ofMinutes(1)));
        batches.add(List.of(row(flagged), row(reversed), row(notDue)));

        ReleaseRunResult result = service.releaseDue(NOW);

        assertThat(result.released()).isZero();
        assertThat(result.failed()).isZero();
        verify(ledgerOps, never()).postRelease(any(), any(), any());
        assertThat(flagged.getStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(notDue.getStatus()).isEqualTo(ConversionStatus.PENDING);
    }

    @Test
    void releaseDue_shouldContinuePastFailingItems_whenHeadOfQueueFails() {
        properties.setReleaseBatchSize(200);
        List<DueRow> failingBatch = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            Conversion failing = pending(NOW.minus(Duration.ofHours(2)).plusSeconds(i));
            failingBatch.add(row(failing));
        }
        Conversion later = pending(NOW.minus(Duration.ofMinutes(1)));
        given(ledgerOps.postRelease(any(), any(), any())).willAnswer(inv -> {
            Conversion c = inv.getArgument(0);
            if (c != later) {
                throw new IllegalStateException("boom");
            }
            return Optional.empty();
        });
        batches.add(failingBatch);
        batches.add(List.of(row(later)));

        ReleaseRunResult result = service.releaseDue(NOW);

        assertThat(result.failed()).isEqualTo(200);
        assertThat(result.released()).isEqualTo(1);
        assertThat(later.getStatus()).isEqualTo(ConversionStatus.APPROVED);
        DueRow lastFailing = failingBatch.get(199);
        assertThat(queryParams).hasSize(2);
        assertThat(queryParams.get(1)).containsEntry("lastId", lastFailing.id().toString())
                .containsEntry("lastHoldUntil", lastFailing.holdUntil().atOffset(java.time.ZoneOffset.UTC).toString());
        assertThat(meterRegistry.counter(ConversionHoldReleaseService.FAILURE_METRIC).count()).isEqualTo(200);
    }

    @Test
    void releaseDue_shouldStopAfterMaxBatches() {
        properties.setReleaseBatchSize(1);
        properties.setReleaseMaxBatchesPerRun(2);
        for (int i = 0; i < 3; i++) {
            batches.add(List.of(row(pending(NOW.minus(Duration.ofMinutes(10 - i))))));
        }

        ReleaseRunResult result = service.releaseDue(NOW);

        assertThat(result.released()).isEqualTo(2);
        assertThat(queryParams).hasSize(2);
    }

    @Test
    void releaseDue_shouldIncrementAttemptsAndBackOff_whenReleaseFails() {
        Conversion failing = pending(NOW.minus(Duration.ofMinutes(1)));
        failing.setReleaseAttempts(1);
        given(ledgerOps.postRelease(any(), any(), any())).willThrow(new IllegalStateException("ledger down"));
        batches.add(List.of(row(failing)));

        ReleaseRunResult result = service.releaseDue(NOW);

        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.flaggedForReview()).isZero();
        assertThat(failing.getStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(failing.getReleaseAttempts()).isEqualTo(2);
        assertThat(failing.getNextReleaseAttemptAt()).isEqualTo(NOW.plus(Duration.ofMinutes(10)));
        assertThat(failing.getLastReleaseError()).isEqualTo("java.lang.IllegalStateException: ledger down");
        assertThat(failing.isReviewRequired()).isFalse();
        verify(historyRepository, never()).save(any());
    }

    @Test
    void releaseDue_shouldFreezeForReview_afterMaxReleaseAttempts() {
        Conversion failing = pending(NOW.minus(Duration.ofMinutes(1)));
        failing.setReleaseAttempts(properties.getMaxReleaseAttempts() - 1);
        given(ledgerOps.postRelease(any(), any(), any())).willThrow(new IllegalStateException("ledger down"));
        batches.add(List.of(row(failing)));

        ReleaseRunResult result = service.releaseDue(NOW);

        assertThat(result.flaggedForReview()).isEqualTo(1);
        assertThat(failing.isReviewRequired()).isTrue();
        assertThat(failing.getReviewReason()).isEqualTo("release failed 5 times");
        assertThat(failing.getStatus()).isEqualTo(ConversionStatus.PENDING);
        ArgumentCaptor<ConversionStatusHistory> history = ArgumentCaptor.forClass(ConversionStatusHistory.class);
        verify(historyRepository).save(history.capture());
        assertThat(history.getValue().isReviewRequired()).isTrue();
        assertThat(meterRegistry.counter(ConversionHoldReleaseService.NEEDS_REVIEW_METRIC).count()).isEqualTo(1);
    }

    @Test
    void releaseDue_shouldNotThrow_whenRecordingTheFailureFails() {
        Conversion failing = pending(NOW.minus(Duration.ofMinutes(1)));
        given(ledgerOps.postRelease(any(), any(), any())).willThrow(new IllegalStateException("ledger down"));
        given(conversionRepository.saveAndFlush(any())).willThrow(new IllegalStateException("db down"));
        batches.add(List.of(row(failing)));

        ReleaseRunResult result = service.releaseDue(NOW);

        assertThat(result.failed()).isEqualTo(1);
    }

    @Test
    void releaseDue_shouldPublishOverdueAndLastRunGauges() {
        ReleaseRunResult result = service.releaseDue(NOW);

        assertThat(result.overdue()).isEqualTo(3);
        assertThat(meterRegistry.get(ConversionHoldReleaseService.OVERDUE_GAUGE).gauge().value()).isEqualTo(3);
        assertThat(meterRegistry.get(ConversionHoldReleaseService.LAST_RUN_GAUGE).gauge().value())
                .isEqualTo(NOW.getEpochSecond());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> params = ArgumentCaptor.forClass(Map.class);
        verify(jdbcTemplate).queryForObject(anyString(), params.capture(), eq(Long.class));
        assertThat(params.getValue().get("before"))
                .isEqualTo(NOW.minus(Duration.ofHours(1)).atOffset(java.time.ZoneOffset.UTC));
    }

    @Test
    void backoff_shouldDoubleFromFiveMinutesAndCapAtSixHours() {
        assertThat(ConversionHoldReleaseService.backoff(1)).isEqualTo(Duration.ofMinutes(5));
        assertThat(ConversionHoldReleaseService.backoff(2)).isEqualTo(Duration.ofMinutes(10));
        assertThat(ConversionHoldReleaseService.backoff(4)).isEqualTo(Duration.ofMinutes(40));
        assertThat(ConversionHoldReleaseService.backoff(7)).isEqualTo(Duration.ofHours(5).plusMinutes(20));
        assertThat(ConversionHoldReleaseService.backoff(8)).isEqualTo(Duration.ofHours(6));
        assertThat(ConversionHoldReleaseService.backoff(1000)).isEqualTo(Duration.ofHours(6));
    }

    private Conversion pending(Instant holdUntil) {
        Conversion conversion = Conversion.builder().id(UUID.randomUUID()).network(network).userId(UUID.randomUUID())
                .externalTxnId("tx").payoutAmount(new BigDecimal("1.0000")).payoutCurrency("USD")
                .marginApplied(new BigDecimal("0.3000")).rewardPoints(700).status(ConversionStatus.PENDING)
                .holdUntil(holdUntil).build();
        conversions.put(conversion.getId(), conversion);
        return conversion;
    }

    private static DueRow row(Conversion conversion) {
        return new DueRow(conversion.getId(), conversion.getHoldUntil());
    }
}
