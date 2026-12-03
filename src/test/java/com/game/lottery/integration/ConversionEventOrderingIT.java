package com.game.lottery.integration;

import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.model.Conversion;
import com.game.lottery.support.PostbackItSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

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
 * Event ordering of one conversion reference (spec 7.6.1, 7.6.2, 12.3): whatever order or concurrency the provider
 * uses, the final state follows from the set of events, and the ledger stays consistent (checked after each test).
 */
class ConversionEventOrderingIT extends PostbackItSupport {

    private static final long TIMEOUT_SECONDS = 30;
    private static final long POINTS = 700;

    private ExecutorService executor;

    @BeforeEach
    void setUpExecutor() {
        executor = Executors.newFixedThreadPool(2);
    }

    @AfterEach
    void tearDownExecutor() {
        executor.shutdownNow();
    }

    @RepeatedTest(20)
    void creditAndReversal_shouldAlwaysEndReversed_whenSentConcurrently() throws Exception {
        UUID userId = newUser();
        String uid = bitlabsUid(userId);
        String tx = uniqueTx();
        CyclicBarrier start = new CyclicBarrier(2);

        Future<Integer> credit = executor.submit(() -> {
            start.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            return bitlabsCallback(credit(uid, tx, "1.00")).andReturn().getResponse().getStatus();
        });
        Future<Integer> reversal = executor.submit(() -> {
            start.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            return bitlabsCallback(reconciliation("r" + tx, tx, "-1.00")).andReturn().getResponse().getStatus();
        });
        assertThat(credit.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isEqualTo(200);
        assertThat(reversal.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isEqualTo(200);

        Conversion conversion = bitlabsConversion(tx);
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.REVERSED);
        assertThat(balance(userId).pending()).isZero();
        assertThat(balance(userId).available()).isZero();
        long credits = ledgerTransactions(conversion.getId(), "CONVERSION_PENDING_CREDIT");
        long reversals = ledgerTransactions(conversion.getId(), "CONVERSION_REVERSAL_PENDING");
        // credit first: L1 then L3; reversal first: the credit creates the conversion REVERSED without ledger
        assertThat(credits).isEqualTo(reversals).isLessThanOrEqualTo(1);
    }

    @Test
    void reinstatementBeforeItsReversal_shouldEndCredited() throws Exception {
        UUID userId = newUser();
        String tx = uniqueTx();
        bitlabsCallback(credit(bitlabsUid(userId), tx, "1.00")).andExpect(status().isOk());

        bitlabsCallback(reconciliation("rr" + tx, tx, "1.00")).andExpect(status().isOk());
        bitlabsCallback(reconciliation("r" + tx, tx, "-1.00")).andExpect(status().isOk());

        Conversion conversion = bitlabsConversion(tx);
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(conversion.getCycle()).isZero();
        assertThat(balance(userId).pending()).isEqualTo(POINTS);
        assertThat(ledgerTransactions(conversion.getId())).isEqualTo(1);
    }

    @Test
    void reversalAndReinstatementBeforeCredit_shouldEndPending() throws Exception {
        UUID userId = newUser();
        String tx = uniqueTx();

        bitlabsCallback(reconciliation("r" + tx, tx, "-1.00")).andExpect(status().isOk())
                .andExpect(content().string("OK"));
        bitlabsCallback(reconciliation("rr" + tx, tx, "1.00")).andExpect(status().isOk());
        assertThat(singlePostbackRow("tx=r" + tx + "&").get("processing_status")).isEqualTo("UNMATCHED");
        assertThat(conversionCount(bitlabs.getId(), tx)).isZero();

        bitlabsCallback(credit(bitlabsUid(userId), tx, "1.00")).andExpect(status().isOk());

        Conversion conversion = bitlabsConversion(tx);
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(conversion.isReviewRequired()).isFalse();
        assertThat(balance(userId).pending()).isEqualTo(POINTS);
        assertThat(ledgerTransactions(conversion.getId(), "CONVERSION_PENDING_CREDIT")).isEqualTo(1);
    }

    @Test
    void reversalBeforeCredit_shouldCreateReversedConversionWithoutLedger() throws Exception {
        UUID userId = newUser();
        String tx = uniqueTx();

        bitlabsCallback(reconciliation("r" + tx, tx, "-1.00")).andExpect(status().isOk());
        bitlabsCallback(credit(bitlabsUid(userId), tx, "1.00")).andExpect(status().isOk());

        Conversion conversion = bitlabsConversion(tx);
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.REVERSED);
        assertThat(conversion.getReversalReason()).isEqualTo("reversed before credit");
        assertThat(ledgerTransactions(conversion.getId())).isZero();
        assertThat(balance(userId).pending()).isZero();
    }

    @Test
    void creditReversalReinstatementReversal_shouldEndReversed() throws Exception {
        UUID userId = newUser();
        String tx = uniqueTx();
        bitlabsCallback(credit(bitlabsUid(userId), tx, "1.00")).andExpect(status().isOk());
        bitlabsCallback(reconciliation("r" + tx, tx, "-1.00")).andExpect(status().isOk());
        bitlabsCallback(reconciliation("rr" + tx, tx, "1.00")).andExpect(status().isOk());
        assertThat(bitlabsConversion(tx).getCycle()).isEqualTo(1);

        bitlabsCallback(reconciliation("rrr" + tx, tx, "-1.00")).andExpect(status().isOk());

        Conversion conversion = bitlabsConversion(tx);
        assertThat(conversion.getStatus()).isEqualTo(ConversionStatus.REVERSED);
        assertThat(conversion.getCycle()).isEqualTo(1);
        assertThat(balance(userId).pending()).isZero();
        assertThat(ledgerTransactions(conversion.getId(), "CONVERSION_REVERSAL_PENDING")).isEqualTo(2);
    }
}
