package com.game.lottery.integration;

import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.model.Conversion;
import com.game.lottery.support.PostbackItSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Admin conversion review (spec 8.4, 12.3) end to end: conversions created by real BitLabs postbacks, reviewed
 * through the admin API. The base class checks ledger integrity after every test.
 */
class ConversionReviewIT extends PostbackItSupport {

    private static final long POINTS_PER_USD = 700;

    private final UUID adminId = UUID.randomUUID();

    @AfterEach
    void restoreNetworkMode() {
        setBitlabsMode("ACTIVE");
    }

    @Test
    void credit_shouldMoveUnderReviewToPendingWithL1() throws Exception {
        UUID userId = newUser();
        String tx = uniqueTx();
        setBitlabsMode("QUARANTINE");
        bitlabsCallback(credit(bitlabsUid(userId), tx, "1.00")).andExpect(status().isOk());
        setBitlabsMode("ACTIVE");
        Conversion underReview = bitlabsConversion(tx);
        assertThat(underReview.getStatus()).isEqualTo(ConversionStatus.UNDER_REVIEW);
        assertThat(balance(userId).pending()).isZero();

        mockMvc.perform(get("/api/v1/admin/conversions").param("needsReview", "true").param("userId",
                        userId.toString()).with(adminJwt(adminId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(underReview.getId().toString()))
                .andExpect(jsonPath("$.content[0].reviewReason").value("network quarantined"))
                .andExpect(jsonPath("$.page.totalElements").value(1));
        mockMvc.perform(get("/api/v1/points/conversions").with(userJwt(userId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].underReview").value(true))
                .andExpect(jsonPath("$.content[0].networkName").value("BitLabs"));

        review(underReview.getId(), "CREDIT", adminId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.rewardPoints").value(POINTS_PER_USD));

        Conversion credited = bitlabsConversion(tx);
        assertThat(credited.getStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(credited.getHoldUntil()).isEqualTo(underReview.getHoldUntil());
        assertThat(balance(userId).pending()).isEqualTo(POINTS_PER_USD);
        assertThat(ledgerTransactions(credited.getId(), "CONVERSION_PENDING_CREDIT")).isEqualTo(1);
        assertThat(auditRows(credited.getId())).isEqualTo(1);
        assertThat(historyActors(credited.getId())).contains(adminId);
    }

    /**
     * A reinstatement received while the network was quarantined and credited by an admin after the cycle-0 hold ran
     * out must start a fresh hold (L5), not be released by the next hold-release run.
     */
    @Test
    void credit_shouldStartFreshHold_whenReinstatedConversionIsCreditedAfterTheOriginalHoldEnded() throws Exception {
        UUID userId = newUser();
        String tx = uniqueTx();
        bitlabsCallback(credit(bitlabsUid(userId), tx, "1.00")).andExpect(status().isOk());
        clock.advance(Duration.ofDays(31));
        releaseDue();
        assertThat(bitlabsConversion(tx).getStatus()).isEqualTo(ConversionStatus.APPROVED);
        bitlabsCallback(reconciliation("r" + tx, tx, "-1.00")).andExpect(status().isOk());
        assertThat(bitlabsConversion(tx).getStatus()).isEqualTo(ConversionStatus.REVERSED);
        setBitlabsMode("QUARANTINE");
        bitlabsCallback(reconciliation("rr" + tx, tx, "1.00")).andExpect(status().isOk());
        setBitlabsMode("ACTIVE");
        Conversion underReview = bitlabsConversion(tx);
        assertThat(underReview.getStatus()).isEqualTo(ConversionStatus.UNDER_REVIEW);
        assertThat(underReview.getCycle()).isEqualTo(1);
        assertThat(underReview.getHoldUntil()).isBefore(clock.instant());

        clock.advance(Duration.ofDays(1));
        review(underReview.getId(), "CREDIT", adminId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"));

        Conversion credited = bitlabsConversion(tx);
        assertThat(credited.getHoldUntil()).isCloseTo(clock.instant().plus(Duration.ofDays(bitlabs.getHoldDays())),
                within(1, ChronoUnit.MINUTES));
        releaseDue();
        assertThat(bitlabsConversion(tx).getStatus()).isEqualTo(ConversionStatus.PENDING);
        assertThat(balance(userId).pending()).isEqualTo(POINTS_PER_USD);
        assertThat(balance(userId).available()).isZero();
        assertThat(ledgerTransactions(credited.getId(), "CONVERSION_REINSTATE_CREDIT")).isEqualTo(1);
    }

    @Test
    void reject_shouldMakeUnderReviewTerminal_withoutLedger() throws Exception {
        UUID userId = newUser();
        String tx = uniqueTx();
        setBitlabsMode("QUARANTINE");
        bitlabsCallback(credit(bitlabsUid(userId), tx, "1.00")).andExpect(status().isOk());

        review(bitlabsConversion(tx).getId(), "REJECT", adminId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"));

        assertThat(ledgerTransactions(bitlabsConversion(tx).getId())).isZero();
        review(bitlabsConversion(tx).getId(), "CREDIT", adminId)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("INVALID_CONVERSION_STATE"));
    }

    @Test
    void applyReversal_shouldReverseFrozenConversion() throws Exception {
        UUID userId = newUser();
        String tx = flaggedConversion(userId);

        review(bitlabsConversion(tx).getId(), "APPLY_REVERSAL", adminId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVERSED"))
                .andExpect(jsonPath("$.reviewRequired").value(false));

        Conversion reversed = bitlabsConversion(tx);
        assertThat(reversed.getReversalReason()).isEqualTo("partial reconciliation confirmed");
        assertThat(balance(userId).pending()).isZero();
        assertThat(ledgerTransactions(reversed.getId(), "CONVERSION_REVERSAL_PENDING")).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM lottery.conversion_events WHERE conversion_ref = ?"
                + " AND source = 'ADMIN' AND kind = 'REVERSAL' AND created_by = ?", Long.class, tx, adminId))
                .isEqualTo(1);
    }

    @Test
    void dismiss_shouldUnfreeze_andNextReleaseRunReleases() throws Exception {
        UUID userId = newUser();
        String tx = flaggedConversion(userId);
        clock.advance(Duration.ofDays(31));
        releaseDue();
        assertThat(bitlabsConversion(tx).getStatus()).isEqualTo(ConversionStatus.PENDING);

        review(bitlabsConversion(tx).getId(), "DISMISS", adminId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.reviewRequired").value(false));
        releaseDue();

        assertThat(bitlabsConversion(tx).getStatus()).isEqualTo(ConversionStatus.APPROVED);
        assertThat(balance(userId).available()).isEqualTo(2 * POINTS_PER_USD);
    }

    @Test
    void review_shouldReturn403_whenAdminReviewsOwnConversion() throws Exception {
        UUID userId = newUser();
        String tx = flaggedConversion(userId);

        review(bitlabsConversion(tx).getId(), "DISMISS", userId)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("SELF_ACTION_FORBIDDEN"));

        assertThat(bitlabsConversion(tx).isReviewRequired()).isTrue();
    }

    @Test
    void review_shouldReturn403_whenNotAdmin() throws Exception {
        UUID userId = newUser();
        String tx = flaggedConversion(userId);

        mockMvc.perform(put("/api/v1/admin/conversions/{id}/review", bitlabsConversion(tx).getId())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"DISMISS\",\"note\":\"x\"}")
                        .with(userJwt(UUID.randomUUID())))
                .andExpect(status().isForbidden());
    }

    @Test
    void postbacks_shouldListRawLogForAdmins_filteredAndNewestFirst() throws Exception {
        // an isolated network, so rows other tests left behind (possibly dated in the future) cannot interfere
        String code = "pb" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        UUID networkId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO lottery.advertiser_networks (id, code, name, adapter_type, secret_ref,"
                + " platform_margin, hold_days, max_payout_per_conversion) VALUES (?, ?, 'Postback list IT',"
                + " 'GENERIC', ?, 0.3000, 7, 10.0000)", networkId, code, code);
        Instant now = clock.instant();
        UUID older = insertPostbackRow(networkId, now.minus(Duration.ofMinutes(2)), "APPLIED", "txn=older");
        UUID newer = insertPostbackRow(networkId, now.minus(Duration.ofMinutes(1)), "APPLIED", "txn=newer");
        insertPostbackRow(networkId, now, "REJECTED_SIGNATURE", "txn=rejected");

        mockMvc.perform(get("/api/v1/admin/postbacks").param("networkCode", code).param("status", "APPLIED")
                        .with(adminJwt(adminId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page.totalElements").value(2))
                .andExpect(jsonPath("$.content[0].id").value(newer.toString()))
                .andExpect(jsonPath("$.content[0].networkCode").value(code))
                .andExpect(jsonPath("$.content[0].rawQuery").value("txn=newer"))
                .andExpect(jsonPath("$.content[0].processingStatus").value("APPLIED"))
                .andExpect(jsonPath("$.content[0].signatureValid").value(true))
                .andExpect(jsonPath("$.content[1].id").value(older.toString()));
        mockMvc.perform(get("/api/v1/admin/postbacks").param("networkCode", code).param("sort", "receivedAt,asc")
                        .with(adminJwt(adminId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page.totalElements").value(3))
                .andExpect(jsonPath("$.content[0].id").value(older.toString()));
        mockMvc.perform(get("/api/v1/admin/postbacks").param("sort", "remoteIp,asc").with(adminJwt(adminId)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
        mockMvc.perform(get("/api/v1/admin/postbacks").with(userJwt(UUID.randomUUID())))
                .andExpect(status().isForbidden());
    }

    private UUID insertPostbackRow(UUID networkId, Instant receivedAt, String status, String rawQuery) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO lottery.postback_events (id, network_id, received_at, remote_ip, http_method,"
                + " raw_query, signature_valid, ip_allowed, processing_status) VALUES (?, ?, ?, '10.0.0.1', 'GET', ?,"
                + " TRUE, TRUE, ?)", id, networkId, Timestamp.from(receivedAt), rawQuery, status);
        return id;
    }

    /** A PENDING 2 USD conversion frozen by a 1 USD reconciliation (amount mismatch). */
    private String flaggedConversion(UUID userId) throws Exception {
        String tx = uniqueTx();
        bitlabsCallback(credit(bitlabsUid(userId), tx, "2.00")).andExpect(status().isOk());
        bitlabsCallback(reconciliation("r" + tx, tx, "-1.00")).andExpect(status().isOk());
        assertThat(bitlabsConversion(tx).isReviewRequired()).isTrue();
        return tx;
    }

    private ResultActions review(UUID conversionId, String action, UUID actor) throws Exception {
        String note = "APPLY_REVERSAL".equals(action) ? "partial reconciliation confirmed" : "checked";
        return mockMvc.perform(put("/api/v1/admin/conversions/{id}/review", conversionId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"action\":\"" + action + "\",\"note\":\"" + note + "\"}")
                .with(adminJwt(actor)));
    }

    private long auditRows(UUID conversionId) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM lottery.admin_audit_log WHERE entity_type ="
                + " 'CONVERSION' AND entity_id = ? AND action = 'CONVERSION_REVIEW'", Long.class, conversionId);
    }

    private java.util.List<UUID> historyActors(UUID conversionId) {
        return jdbcTemplate.queryForList("SELECT actor_id FROM lottery.conversion_status_history"
                + " WHERE conversion_id = ? AND actor_id IS NOT NULL", UUID.class, conversionId);
    }
}
