package com.game.lottery.service.conversion;

import com.game.lottery.config.ConversionsProperties;
import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.model.Conversion;
import com.game.lottery.persistence.LockTimeouts;
import com.game.lottery.repository.ConversionRepository;
import com.game.lottery.service.conversion.ConversionHistoryRecorder.Change;
import com.game.lottery.service.ledger.ConversionLedgerOps;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Moves due conversions from PENDING to APPROVED (spec 7.8, ledger L2). Keyset pagination over
 * {@code (hold_until, id)} so failing items never block the head of the queue; every item runs in its own
 * transaction; a failing item gets an exponential backoff and, after {@code max-release-attempts}, is frozen for admin
 * review. Never throws for a single item; idempotent by the state re-check under the row lock and the ledger key.
 */
@Slf4j
@Service
public class ConversionHoldReleaseService {

    static final String SUCCESS_METRIC = "points.release.success";
    static final String FAILURE_METRIC = "points.release.failure";
    static final String NEEDS_REVIEW_METRIC = "points.release.needs_review";
    static final String LAST_RUN_GAUGE = "points.release.last_run_epoch_seconds";
    static final String OVERDUE_GAUGE = "points.release.overdue";
    static final String RELEASE_DESCRIPTION = "Hold released";
    static final String REASON_RELEASED = "hold released";
    static final Duration BASE_BACKOFF = Duration.ofMinutes(5);
    static final Duration MAX_BACKOFF = Duration.ofHours(6);
    static final Duration OVERDUE_AFTER = Duration.ofHours(1);
    static final int MAX_ERROR_LENGTH = 500;
    /** {@code 5 min × 2^7} already exceeds the 6 h cap; larger exponents are clamped to avoid overflow. */
    private static final int MAX_BACKOFF_EXPONENT = 7;
    private static final String START_HOLD_UNTIL = "-infinity";
    private static final String START_ID = "00000000-0000-0000-0000-000000000000";

    private static final String DUE_BATCH_SQL = """
            SELECT id, hold_until FROM lottery.conversions
            WHERE status = 'PENDING' AND review_required = FALSE AND hold_until <= :now
              AND (next_release_attempt_at IS NULL OR next_release_attempt_at <= :now)
              AND (hold_until, id) > (CAST(:lastHoldUntil AS timestamptz), CAST(:lastId AS uuid))
            ORDER BY hold_until, id
            LIMIT :limit
            """;
    private static final String OVERDUE_SQL = """
            SELECT count(*) FROM lottery.conversions
            WHERE status = 'PENDING' AND review_required = FALSE AND hold_until < :before
            """;

    /** Outcome of one run. */
    public record ReleaseRunResult(int released, int failed, int flaggedForReview, long overdue) {
    }

    /** One row of the keyset query. */
    record DueRow(UUID id, Instant holdUntil) {
    }

    private enum ItemOutcome { RELEASED, SKIPPED }

    private final ConversionRepository conversionRepository;
    private final ConversionLedgerOps ledgerOps;
    private final ConversionHistoryRecorder historyRecorder;
    private final LockTimeouts lockTimeouts;
    private final ConversionsProperties properties;
    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final TransactionTemplate itemTransaction;
    private final TransactionTemplate failureTransaction;
    private final MeterRegistry meterRegistry;
    private final AtomicLong lastRunEpochSeconds = new AtomicLong();
    private final AtomicLong overdue = new AtomicLong();

    public ConversionHoldReleaseService(ConversionRepository conversionRepository, ConversionLedgerOps ledgerOps,
            ConversionHistoryRecorder historyRecorder, LockTimeouts lockTimeouts, ConversionsProperties properties,
            NamedParameterJdbcTemplate jdbcTemplate, PlatformTransactionManager transactionManager,
            ObjectProvider<MeterRegistry> meterRegistry) {
        this.conversionRepository = conversionRepository;
        this.ledgerOps = ledgerOps;
        this.historyRecorder = historyRecorder;
        this.lockTimeouts = lockTimeouts;
        this.properties = properties;
        this.jdbcTemplate = jdbcTemplate;
        this.itemTransaction = new TransactionTemplate(transactionManager);
        this.failureTransaction = new TransactionTemplate(transactionManager);
        this.failureTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.meterRegistry = meterRegistry.getIfAvailable(() -> Metrics.globalRegistry);
        Gauge.builder(LAST_RUN_GAUGE, lastRunEpochSeconds, AtomicLong::get).register(this.meterRegistry);
        Gauge.builder(OVERDUE_GAUGE, overdue, AtomicLong::get).register(this.meterRegistry);
    }

    /** Releases every conversion due at {@code now} (bounded by batch size × max batches per run). */
    public ReleaseRunResult releaseDue(Instant now) {
        int released = 0;
        int failed = 0;
        int flagged = 0;
        String lastHoldUntil = START_HOLD_UNTIL;
        String lastId = START_ID;
        int batchSize = properties.getReleaseBatchSize();
        for (int batch = 0; batch < properties.getReleaseMaxBatchesPerRun(); batch++) {
            List<DueRow> rows = jdbcTemplate.query(DUE_BATCH_SQL,
                    Map.of("now", utc(now), "lastHoldUntil", lastHoldUntil, "lastId", lastId, "limit", batchSize),
                    (rs, i) -> new DueRow(rs.getObject("id", UUID.class),
                            rs.getObject("hold_until", OffsetDateTime.class).toInstant()));
            for (DueRow row : rows) {
                try {
                    if (releaseOne(row.id(), now) == ItemOutcome.RELEASED) {
                        released++;
                    }
                } catch (RuntimeException ex) {
                    failed++;
                    if (recordFailure(row.id(), ex, now)) {
                        flagged++;
                    }
                }
            }
            if (rows.size() < batchSize) {
                break;
            }
            DueRow last = rows.get(rows.size() - 1);
            lastHoldUntil = utc(last.holdUntil()).toString();
            lastId = last.id().toString();
        }
        long overdueCount = countOverdue(now);
        overdue.set(overdueCount);
        lastRunEpochSeconds.set(now.getEpochSecond());
        if (released > 0 || failed > 0) {
            log.info("Hold release run released={} failed={} flaggedForReview={} overdue={}", released, failed,
                    flagged, overdueCount);
        }
        return new ReleaseRunResult(released, failed, flagged, overdueCount);
    }

    /** {@code PENDING}, not frozen, {@code hold_until < now − 1 h} (gauge {@code points.release.overdue}). */
    public long countOverdue(Instant now) {
        Long count = jdbcTemplate.queryForObject(OVERDUE_SQL, Map.of("before", utc(now.minus(OVERDUE_AFTER))),
                Long.class);
        return count == null ? 0 : count;
    }

    /** Backoff after the {@code attempts}-th failure: {@code min(5 min × 2^(attempts−1), 6 h)}. */
    static Duration backoff(int attempts) {
        int exponent = Math.min(Math.max(attempts - 1, 0), MAX_BACKOFF_EXPONENT);
        Duration delay = BASE_BACKOFF.multipliedBy(1L << exponent);
        return delay.compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : delay;
    }

    private ItemOutcome releaseOne(UUID conversionId, Instant now) {
        return itemTransaction.execute(status -> {
            lockTimeouts.apply();
            Conversion conversion = conversionRepository.findByIdForUpdate(conversionId).orElse(null);
            if (conversion == null || conversion.getStatus() != ConversionStatus.PENDING
                    || conversion.isReviewRequired() || conversion.getHoldUntil().isAfter(now)) {
                // Changed since the batch query (reversed, flagged, re-held by a reinstatement): nothing to do
                return ItemOutcome.SKIPPED;
            }
            MDC.put("conversionId", conversionId.toString());
            try {
                UUID txnId = ledgerOps.postRelease(conversion, RELEASE_DESCRIPTION, null).orElse(null);
                conversion.setStatus(ConversionStatus.APPROVED);
                conversion.setApprovedAt(now);
                conversion.setReleaseAttempts(0);
                conversion.setNextReleaseAttemptAt(null);
                conversion.setLastReleaseError(null);
                conversionRepository.saveAndFlush(conversion);
                historyRecorder.record(conversion, new Change(ConversionStatus.PENDING, REASON_RELEASED, null, txnId,
                        null), now);
                meterRegistry.counter(SUCCESS_METRIC).increment();
                log.info("Conversion released conversionId={} userId={} points={}", conversionId,
                        conversion.getUserId(), conversion.getRewardPoints());
                return ItemOutcome.RELEASED;
            } finally {
                MDC.remove("conversionId");
            }
        });
    }

    /**
     * Records a failed attempt in its own transaction. Returns {@code true} when the conversion was frozen for review.
     * Never throws: a failure here is logged and the item is retried on the next run.
     */
    private boolean recordFailure(UUID conversionId, RuntimeException cause, Instant now) {
        meterRegistry.counter(FAILURE_METRIC).increment();
        log.warn("Conversion release failed conversionId={} error={}", conversionId, cause.toString());
        try {
            Boolean flagged = failureTransaction.execute(status -> {
                lockTimeouts.apply();
                Conversion conversion = conversionRepository.findByIdForUpdate(conversionId).orElse(null);
                if (conversion == null || conversion.getStatus() != ConversionStatus.PENDING
                        || conversion.isReviewRequired()) {
                    return false;
                }
                int attempts = conversion.getReleaseAttempts() + 1;
                conversion.setReleaseAttempts(attempts);
                conversion.setNextReleaseAttemptAt(now.plus(backoff(attempts)));
                conversion.setLastReleaseError(errorText(cause));
                boolean freeze = attempts >= properties.getMaxReleaseAttempts();
                if (freeze) {
                    String reason = "release failed " + attempts + " times";
                    conversion.setReviewRequired(true);
                    conversion.setReviewReason(reason);
                    historyRecorder.record(conversion, new Change(ConversionStatus.PENDING, reason, null, null, null),
                            now);
                }
                conversionRepository.saveAndFlush(conversion);
                return freeze;
            });
            if (Boolean.TRUE.equals(flagged)) {
                meterRegistry.counter(NEEDS_REVIEW_METRIC).increment();
                log.error("Conversion frozen for review after repeated release failures conversionId={}",
                        conversionId);
                return true;
            }
        } catch (RuntimeException ex) {
            log.error("Could not record the release failure conversionId={}", conversionId, ex);
        }
        return false;
    }

    private static String errorText(Throwable cause) {
        String text = cause.getClass().getName() + ": " + cause.getMessage();
        return text.length() <= MAX_ERROR_LENGTH ? text : text.substring(0, MAX_ERROR_LENGTH);
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
