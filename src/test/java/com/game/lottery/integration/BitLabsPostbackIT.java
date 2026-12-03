package com.game.lottery.integration;

import com.game.lottery.dto.points.PointsBalanceDto;
import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.model.Conversion;
import com.game.lottery.support.PostbackItSupport;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * BitLabs postbacks end to end (spec 12.3): signed callbacks over MockMvc from the allowlisted IP, conversions, the
 * points ledger and the raw log. The base class checks ledger integrity after every test.
 */
class BitLabsPostbackIT extends PostbackItSupport {

    private static final int PARALLEL = 20;
    private static final long TIMEOUT_SECONDS = 30;
    private static final long POINTS_PER_USD = 700;

    @Test
    void credit_shouldCreatePendingConversion_andBeIdempotent_whenSentTwice() throws Exception {
        UUID userId = newUser();
        String uid = bitlabsUid(userId);
        String tx = uniqueTx();

        bitlabsCallback(credit(uid, tx, "1.00")).andExpect(status().isOk()).andExpect(content().string("OK"));

        Conversion conversion = bitlabsConversion(tx);
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(conversion.getUserId()).isEqualTo(userId);
        assertThat(conversion.getRewardPoints()).isEqualTo(POINTS_PER_USD);
        assertThat(conversion.getHoldUntil()).isAfter(clock.instant().plus(Duration.ofDays(29)));
        assertThat(balance(userId).pending()).isEqualTo(POINTS_PER_USD);
        Map<String, Object> row = singlePostbackRow("tx=" + tx);
        assertThat(row.get("processing_status")).isEqualTo("APPLIED");
        assertThat(row.get("sampled")).isEqualTo(false);
        assertThat(row.get("event_kind")).isEqualTo("CREDIT");
        assertThat(row.get("provider_event_key")).isEqualTo("CREDIT:" + tx);
        assertThat(row.get("conversion_id")).isEqualTo(conversion.getId());

        bitlabsCallback(credit(uid, tx, "1.00")).andExpect(status().isOk()).andExpect(content().string("OK"));

        assertThat(conversionCount(bitlabs.getId(), tx)).isEqualTo(1);
        assertThat(ledgerTransactions(conversion.getId())).isEqualTo(1);
        assertThat(balance(userId).pending()).isEqualTo(POINTS_PER_USD);
        assertThat(postbackRows("tx=" + tx)).extracting(r -> r.get("processing_status"))
                .containsExactly("DUPLICATE", "APPLIED");
    }

    @Test
    void credit_shouldCreditExactlyOnce_whenTwentyIdenticalCallbacksArriveInParallel() throws Exception {
        UUID userId = newUser();
        String uid = bitlabsUid(userId);
        String tx = uniqueTx();
        String query = credit(uid, tx, "1.00");
        ExecutorService executor = Executors.newFixedThreadPool(PARALLEL);
        try {
            CyclicBarrier start = new CyclicBarrier(PARALLEL);
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < PARALLEL; i++) {
                futures.add(executor.submit(() -> {
                    start.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                    return bitlabsCallback(query).andReturn().getResponse().getStatus();
                }));
            }
            for (Future<Integer> future : futures) {
                assertThat(future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isEqualTo(200);
            }
        } finally {
            executor.shutdownNow();
        }

        Conversion conversion = bitlabsConversion(tx);
        assertThat(conversionCount(bitlabs.getId(), tx)).isEqualTo(1);
        assertThat(ledgerTransactions(conversion.getId(), "CONVERSION_PENDING_CREDIT")).isEqualTo(1);
        assertThat(balance(userId).pending()).isEqualTo(POINTS_PER_USD);
        assertThat(postbackRows("tx=" + tx)).extracting(r -> r.get("processing_status"))
                .containsOnly("APPLIED", "DUPLICATE").filteredOn("APPLIED"::equals).hasSize(1);
    }

    @Test
    void callback_shouldReturn403RejectedSignature_whenHashIsWrong() throws Exception {
        String tx = uniqueTx();
        String query = credit(bitlabsUid(newUser()), tx, "1.00");
        String tampered = signedBitlabsQuery(query).replace("usd=1.00", "usd=9.00");

        bitlabsCallbackFrom(BITLABS_IP, tampered).andExpect(status().isForbidden())
                .andExpect(content().string("FORBIDDEN"));

        Map<String, Object> row = singlePostbackRow("tx=" + tx);
        assertThat(row.get("processing_status")).isEqualTo("REJECTED_SIGNATURE");
        assertThat(row.get("signature_valid")).isEqualTo(false);
        assertThat(row.get("ip_allowed")).isEqualTo(true);
        assertThat(row.get("sampled")).isEqualTo(false);
        assertThat(conversionCount(bitlabs.getId(), tx)).isZero();
    }

    @Test
    void callback_shouldReturn403RejectedIp_whenSentFromLoopback() throws Exception {
        // a fresh minute so the per-network sampling budget is not used up by other tests
        clock.advance(Duration.ofHours(3));
        String tx = uniqueTx();
        String query = signedBitlabsQuery(credit(bitlabsUid(newUser()), tx, "1.00")).replace("usd=1.00", "usd=2.00");

        bitlabsCallbackFrom("127.0.0.1", query).andExpect(status().isForbidden())
                .andExpect(content().string("FORBIDDEN"));

        Map<String, Object> row = singlePostbackRow("tx=" + tx);
        assertThat(row.get("processing_status")).isEqualTo("REJECTED_IP");
        assertThat(row.get("ip_allowed")).isEqualTo(false);
        assertThat(row.get("signature_valid")).isEqualTo(false);
        assertThat(row.get("sampled")).isEqualTo(true);
        assertThat(conversionCount(bitlabs.getId(), tx)).isZero();
    }

    @Test
    void callback_shouldReturn403WithFullRow_whenValidSignatureFromLoopback() throws Exception {
        String tx = uniqueTx();

        bitlabsCallbackFrom("127.0.0.1", signedBitlabsQuery(credit(bitlabsUid(newUser()), tx, "1.00")))
                .andExpect(status().isForbidden());

        Map<String, Object> row = singlePostbackRow("tx=" + tx);
        assertThat(row.get("processing_status")).isEqualTo("REJECTED_IP");
        assertThat(row.get("signature_valid")).isEqualTo(true);
        assertThat(row.get("sampled")).isEqualTo(false);
    }

    @Test
    void credit_shouldReturn200UnknownUser_whenUidUnknown() throws Exception {
        String tx = uniqueTx();

        bitlabsCallback(credit("ZZZZZZZZZZZZZZZZZZZZZZ", tx, "1.00")).andExpect(status().isOk());

        assertThat(singlePostbackRow("tx=" + tx).get("processing_status")).isEqualTo("UNKNOWN_USER");
        assertThat(conversionCount(bitlabs.getId(), tx)).isZero();
    }

    @Test
    void reconciliation_shouldReversePendingCredit_whenBeforeRelease() throws Exception {
        UUID userId = newUser();
        String tx = uniqueTx();
        bitlabsCallback(credit(bitlabsUid(userId), tx, "1.00")).andExpect(status().isOk());

        bitlabsCallback(reconciliation("r" + tx, tx, "-1.00")).andExpect(status().isOk());

        Conversion conversion = bitlabsConversion(tx);
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.REVERSED);
        assertThat(conversion.getReversalReason()).isEqualTo("network reversal");
        assertThat(balance(userId)).isEqualTo(new PointsBalanceDto(0, 0, 0, 0, balance(userId).minRedemptionPoints()));
        assertThat(ledgerTransactions(conversion.getId(), "CONVERSION_REVERSAL_PENDING")).isEqualTo(1);
        assertThat(singlePostbackRow("tx=r" + tx).get("event_kind")).isEqualTo("REVERSAL");
    }

    @Test
    void release_shouldMakePointsAvailable_andLaterReconciliationCreatesDebt_whenPartlySpent() throws Exception {
        UUID userId = newUser();
        String tx = uniqueTx();
        bitlabsCallback(credit(bitlabsUid(userId), tx, "1.00")).andExpect(status().isOk());
        Conversion conversion = bitlabsConversion(tx);

        clock.advance(Duration.ofDays(31));
        releaseDue();
        assertThat(bitlabsConversion(tx).getStatus()).isEqualTo(ConversionStatus.APPROVED);
        assertThat(balance(userId).available()).isEqualTo(POINTS_PER_USD);
        assertThat(balance(userId).pending()).isZero();

        reserveRedemption(userId, 300);
        assertThat(balance(userId).available()).isEqualTo(400);

        bitlabsCallback(reconciliation("r" + tx, tx, "-1.00")).andExpect(status().isOk());

        Conversion reversed = bitlabsConversion(tx);
        assertThat(reversed.getStatus()).isEqualTo(ConversionStatus.REVERSED);
        assertThat(reversed.getClawbackPoints()).isEqualTo(400);
        assertThat(reversed.getDebtPoints()).isEqualTo(300);
        PointsBalanceDto after = balance(userId);
        assertThat(after.available()).isZero();
        assertThat(after.reserved()).isEqualTo(300);
        assertThat(after.debt()).isEqualTo(300);
    }

    @Test
    void reconciliation_shouldReinstateReversedConversion_whenPositive() throws Exception {
        UUID userId = newUser();
        String tx = uniqueTx();
        bitlabsCallback(credit(bitlabsUid(userId), tx, "1.00")).andExpect(status().isOk());
        bitlabsCallback(reconciliation("r" + tx, tx, "-1.00")).andExpect(status().isOk());

        bitlabsCallback(reconciliation("rr" + tx, tx, "1.00")).andExpect(status().isOk());

        Conversion conversion = bitlabsConversion(tx);
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(conversion.getCycle()).isEqualTo(1);
        assertThat(conversion.getReversedAt()).isNull();
        assertThat(balance(userId).pending()).isEqualTo(POINTS_PER_USD);
        assertThat(ledgerTransactions(conversion.getId(), "CONVERSION_REINSTATE_CREDIT")).isEqualTo(1);
    }

    @Test
    void negativeComplete_shouldBeTreatedAsReversal_whenRefPresent() throws Exception {
        UUID userId = newUser();
        String uid = bitlabsUid(userId);
        String tx = uniqueTx();
        bitlabsCallback(credit(uid, tx, "1.00")).andExpect(status().isOk());

        bitlabsCallback("uid=" + uid + "&tx=or" + tx + "&ref=" + tx + "&type=COMPLETE&usd=-1.00")
                .andExpect(status().isOk());

        assertThat(bitlabsConversion(tx).getStatus()).isEqualTo(ConversionStatus.REVERSED);
        assertThat(balance(userId).pending()).isZero();
    }

    @Test
    void negativeWithoutRef_shouldReturn200NeedsReview_andChangeNothing() throws Exception {
        UUID userId = newUser();
        String uid = bitlabsUid(userId);
        String tx = uniqueTx();
        bitlabsCallback(credit(uid, tx, "1.00")).andExpect(status().isOk());

        bitlabsCallback("uid=" + uid + "&tx=n" + tx + "&usd=-1.00").andExpect(status().isOk())
                .andExpect(content().string("OK"));

        assertThat(singlePostbackRow("tx=n" + tx).get("processing_status")).isEqualTo("NEEDS_REVIEW");
        assertThat(bitlabsConversion(tx).getStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(balance(userId).pending()).isEqualTo(POINTS_PER_USD);
    }

    @Test
    void reconciliation_shouldFlagForReview_whenAmountDiffers() throws Exception {
        UUID userId = newUser();
        String tx = uniqueTx();
        bitlabsCallback(credit(bitlabsUid(userId), tx, "2.00")).andExpect(status().isOk());

        bitlabsCallback(reconciliation("r" + tx, tx, "-1.00")).andExpect(status().isOk());

        Conversion conversion = bitlabsConversion(tx);
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(conversion.isReviewRequired()).isTrue();
        assertThat(conversion.getReviewReason()).isEqualTo("reconciliation amount mismatch");
        assertThat(balance(userId).pending()).isEqualTo(2 * POINTS_PER_USD);

        clock.advance(Duration.ofDays(31));
        releaseDue();

        assertThat(bitlabsConversion(tx).getStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(bitlabsConversion(tx).isReviewRequired()).isTrue();
        assertThat(balance(userId).pending()).isEqualTo(2 * POINTS_PER_USD);
        assertThat(balance(userId).available()).isZero();
    }

    @Test
    void nonCompletedState_shouldBeIgnored() throws Exception {
        String tx = uniqueTx();

        bitlabsCallback("uid=" + bitlabsUid(newUser()) + "&tx=" + tx + "&usd=1.00&state=PENDING")
                .andExpect(status().isOk());

        assertThat(singlePostbackRow("tx=" + tx).get("processing_status")).isEqualTo("IGNORED");
        assertThat(conversionCount(bitlabs.getId(), tx)).isZero();
    }

    @Test
    void callback_shouldReturn403_whenNetworkDisabled() throws Exception {
        String tx = uniqueTx();
        String uid = bitlabsUid(newUser());
        setBitlabsMode("DISABLED");
        try {
            bitlabsCallback(credit(uid, tx, "1.00")).andExpect(status().isForbidden());
        } finally {
            setBitlabsMode("ACTIVE");
        }
        assertThat(conversionCount(bitlabs.getId(), tx)).isZero();
    }

    @Test
    void credit_shouldCreateUnderReviewWithoutLedger_whenNetworkQuarantined() throws Exception {
        UUID userId = newUser();
        String uid = bitlabsUid(userId);
        String tx = uniqueTx();
        setBitlabsMode("QUARANTINE");
        try {
            bitlabsCallback(credit(uid, tx, "1.00")).andExpect(status().isOk());
        } finally {
            setBitlabsMode("ACTIVE");
        }

        Conversion conversion = bitlabsConversion(tx);
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.UNDER_REVIEW);
        assertThat(conversion.getReviewReason()).isEqualTo("network quarantined");
        assertThat(ledgerTransactions(conversion.getId())).isZero();
        assertThat(balance(userId).pending()).isZero();
    }
}
