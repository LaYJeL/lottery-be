package com.game.lottery.integration;

import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.model.Conversion;
import com.game.lottery.service.conversion.ConversionRematchService;
import com.game.lottery.support.PostbackItSupport;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Hold release (spec 7.8, 12.3) against the real database, called through the service (never the ShedLock job).
 * The base class checks ledger integrity after every test.
 */
class HoldReleaseJobIT extends PostbackItSupport {

    private static final long POINTS_PER_USD = 700;
    private static final long TIMEOUT_SECONDS = 30;

    @Autowired
    private ConversionRematchService rematchService;

    @Test
    void releaseDue_shouldReleaseOnlyDueConversions_andBeIdempotent() throws Exception {
        UUID userId = newUser();
        String uid = bitlabsUid(userId);
        String dueTx = uniqueTx();
        bitlabsCallback(credit(uid, dueTx, "1.00")).andExpect(status().isOk());
        clock.advance(Duration.ofDays(15));
        String notDueTx = uniqueTx();
        bitlabsCallback(credit(uid, notDueTx, "2.00")).andExpect(status().isOk());
        clock.advance(Duration.ofDays(16));

        releaseDue();

        Conversion due = bitlabsConversion(dueTx);
        assertThat(due.getStatus()).isEqualTo(ConversionStatus.APPROVED);
        assertThat(due.getApprovedAt()).isNotNull();
        assertThat(bitlabsConversion(notDueTx).getStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(balance(userId).available()).isEqualTo(POINTS_PER_USD);
        assertThat(balance(userId).pending()).isEqualTo(2 * POINTS_PER_USD);
        assertThat(historyReasons(due.getId())).contains("hold released");

        releaseDue();

        assertThat(ledgerTransactions(due.getId(), "CONVERSION_RELEASE")).isEqualTo(1);
        assertThat(balance(userId).available()).isEqualTo(POINTS_PER_USD);
        assertThat(bitlabsConversion(notDueTx).getStatus()).isEqualTo(ConversionStatus.PENDING);
    }

    @Test
    void releaseDue_shouldSkipConversionInBackoff_untilNextAttemptIsDue() throws Exception {
        UUID userId = newUser();
        String tx = uniqueTx();
        bitlabsCallback(credit(bitlabsUid(userId), tx, "1.00")).andExpect(status().isOk());
        UUID conversionId = bitlabsConversion(tx).getId();
        clock.advance(Duration.ofDays(31));
        jdbcTemplate.update("UPDATE lottery.conversions SET release_attempts = 1, next_release_attempt_at = ?"
                + " WHERE id = ?", java.sql.Timestamp.from(clock.instant().plus(Duration.ofMinutes(5))),
                conversionId);

        releaseDue();
        assertThat(bitlabsConversion(tx).getStatus()).isEqualTo(ConversionStatus.PENDING);

        clock.advance(Duration.ofMinutes(6));
        releaseDue();

        Conversion released = bitlabsConversion(tx);
        assertThat(released.getStatus()).isEqualTo(ConversionStatus.APPROVED);
        assertThat(released.getReleaseAttempts()).isZero();
        assertThat(released.getNextReleaseAttemptAt()).isNull();
    }

    /**
     * Release and a network reversal race on the same conversion: both take the conversion row lock, so the result
     * is either "reversed while pending" (L3, no release) or "released, then clawed back" (L2 + L4).
     */
    @RepeatedTest(5)
    void releaseDue_shouldStayConsistent_whenReversalArrivesConcurrently() throws Exception {
        UUID userId = newUser();
        String tx = uniqueTx();
        bitlabsCallback(credit(bitlabsUid(userId), tx, "1.00")).andExpect(status().isOk());
        UUID conversionId = bitlabsConversion(tx).getId();
        clock.advance(Duration.ofDays(31));

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            CyclicBarrier barrier = new CyclicBarrier(2);
            Future<?> release = executor.submit(() -> {
                barrier.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                return releaseDue();
            });
            Future<?> reversal = executor.submit(() -> {
                barrier.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                return bitlabsCallback(reconciliation("r" + tx, tx, "-1.00")).andReturn().getResponse().getStatus();
            });
            release.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            assertThat(reversal.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isEqualTo(200);
        } finally {
            executor.shutdownNow();
        }

        Conversion conversion = bitlabsConversion(tx);
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.REVERSED);
        assertThat(balance(userId).pending()).isZero();
        assertThat(balance(userId).available()).isZero();
        assertThat(balance(userId).debt()).isZero();
        long released = ledgerTransactions(conversionId, "CONVERSION_RELEASE");
        if (released == 1) {
            assertThat(ledgerTransactions(conversionId, "CONVERSION_REVERSAL_CLAWBACK")).isEqualTo(1);
            assertThat(conversion.getClawbackPoints()).isEqualTo(POINTS_PER_USD);
        } else {
            assertThat(released).isZero();
            assertThat(ledgerTransactions(conversionId, "CONVERSION_REVERSAL_PENDING")).isEqualTo(1);
        }

        releaseDue();
        assertThat(bitlabsConversion(tx).getStatus()).isEqualTo(ConversionStatus.REVERSED);
    }

    /** Re-match (spec 7.6.3): a matching reversal event that was never resolved is applied by the sweep. */
    @Test
    void rematch_shouldApplyUnresolvedReversalEvent_andBeIdempotent() throws Exception {
        UUID userId = newUser();
        String tx = uniqueTx();
        bitlabsCallback(credit(bitlabsUid(userId), tx, "1.00")).andExpect(status().isOk());
        UUID conversionId = bitlabsConversion(tx).getId();
        // simulates an event that a crash or bug left without its state change
        jdbcTemplate.update("INSERT INTO lottery.conversion_events (id, network_id, provider_event_key, conversion_ref,"
                + " kind, source, signed_amount, received_at) VALUES (?, ?, ?, ?, 'REVERSAL', 'POSTBACK', -1.0000, ?)",
                UUID.randomUUID(), bitlabs.getId(), "REVERSAL:r" + tx, tx, java.sql.Timestamp.from(clock.instant()));

        ConversionRematchService.RematchRunResult first = rematchService.run(clock.instant());

        assertThat(first.changed()).isGreaterThanOrEqualTo(1);
        assertThat(first.failed()).isZero();
        Conversion reversed = bitlabsConversion(tx);
        assertThat(reversed.getStatus()).isEqualTo(ConversionStatus.REVERSED);
        assertThat(ledgerTransactions(conversionId, "CONVERSION_REVERSAL_PENDING")).isEqualTo(1);
        assertThat(balance(userId).pending()).isZero();

        rematchService.run(clock.instant());

        assertThat(ledgerTransactions(conversionId, "CONVERSION_REVERSAL_PENDING")).isEqualTo(1);
        assertThat(bitlabsConversion(tx).getVersion()).isEqualTo(reversed.getVersion());
    }

    /** The unmatched-events gauge counts events between the 90-day lookback and 7 days ago, per network. */
    @Test
    void rematch_shouldCountUnmatchedEventsWithinLookbackOnly() {
        UUID networkId = UUID.randomUUID();
        String code = "rm" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        jdbcTemplate.update("INSERT INTO lottery.advertiser_networks (id, code, name, adapter_type, secret_ref,"
                + " platform_margin, hold_days, max_payout_per_conversion) VALUES (?, ?, 'Rematch IT', 'GENERIC', ?,"
                + " 0.3000, 7, 10.0000)", networkId, code, code);
        Instant now = clock.instant();
        insertUnmatchedEvent(networkId, now.minus(Duration.ofDays(1)));    // too recent
        insertUnmatchedEvent(networkId, now.minus(Duration.ofDays(10)));   // counted
        insertUnmatchedEvent(networkId, now.minus(Duration.ofDays(89)));   // counted
        insertUnmatchedEvent(networkId, now.minus(Duration.ofDays(120)));  // outside the lookback

        ConversionRematchService.RematchRunResult result = rematchService.run(now);

        assertThat(result.unmatchedByNetwork()).containsEntry(code, 2L);
    }

    private void insertUnmatchedEvent(UUID networkId, Instant receivedAt) {
        String ref = "unmatched-" + UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO lottery.conversion_events (id, network_id, provider_event_key, conversion_ref,"
                + " kind, source, signed_amount, received_at) VALUES (?, ?, ?, ?, 'REVERSAL', 'POSTBACK', -1.0000, ?)",
                UUID.randomUUID(), networkId, "REVERSAL:" + ref, ref, java.sql.Timestamp.from(receivedAt));
    }

    private java.util.List<String> historyReasons(UUID conversionId) {
        return jdbcTemplate.queryForList("SELECT reason FROM lottery.conversion_status_history"
                + " WHERE conversion_id = ? ORDER BY created_at", String.class, conversionId);
    }
}
