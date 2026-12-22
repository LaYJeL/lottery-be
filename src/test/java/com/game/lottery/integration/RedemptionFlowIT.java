package com.game.lottery.integration;

import com.game.lottery.enums.RedemptionStatus;
import com.game.lottery.exception.IdempotencyRequestInProgressException;
import com.game.lottery.service.idempotency.IdempotencyService;
import com.game.lottery.service.idempotency.IdempotencyService.Proceed;
import com.game.lottery.service.idempotency.IdempotencyService.Replay;
import com.game.lottery.service.ledger.SystemAccounts;
import com.game.lottery.support.PostbackItSupport;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.sql.Timestamp;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Redemption end to end (spec 8, 12.3): points earned through real BitLabs postbacks and the hold release, phone
 * verification by the admin override, options created through the admin API, redemptions through the user API.
 * The base class checks ledger integrity (incl. I7d redemption ↔ ledger) after every test.
 */
class RedemptionFlowIT extends PostbackItSupport {

    /** {@code floor(20.00 USD × 1000 × 0.7)}. */
    private static final long POINTS_PER_20_USD = 14_000;
    private static final Duration PAST_ELIGIBILITY = Duration.ofDays(46);
    private static final int PARALLEL_CREATES = 10;
    private static final long TIMEOUT_SECONDS = 60;
    private static final String SCOPE = "REDEMPTION_CREATE";

    @Autowired
    private IdempotencyService idempotencyService;

    private final UUID adminId = UUID.randomUUID();

    @Test
    void create_shouldRequireVerifiedPhone_untilAdminOverride() throws Exception {
        UUID userId = earningUser(1);
        clock.advance(PAST_ELIGIBILITY);
        releaseDue();
        UUID optionId = createOption(5_000, "5.00");

        createRedemption(userId, optionId, newKey())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("PHONE_NOT_VERIFIED"));
        mockMvc.perform(get("/api/v1/redemptions/eligibility").with(userJwt(userId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eligible").value(false))
                .andExpect(jsonPath("$.reasons[0]").value("PHONE_NOT_VERIFIED"));

        verifyPhone(userId);

        mockMvc.perform(get("/api/v1/redemptions/eligibility").with(userJwt(userId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eligible").value(true))
                .andExpect(jsonPath("$.reasons").isEmpty())
                .andExpect(jsonPath("$.eligibleFrom").doesNotExist())
                .andExpect(jsonPath("$.remainingDailyPoints").value(50_000))
                .andExpect(jsonPath("$.minRedemptionPoints").value(5_000));
        createRedemption(userId, optionId, newKey()).andExpect(status().isCreated());
    }

    @Test
    void create_shouldReturn403NotEligible_whileAccountYoungerThan45Days() throws Exception {
        UUID userId = earningUser(1);
        verifyPhone(userId);
        UUID optionId = createOption(5_000, "5.00");
        clock.advance(Duration.ofDays(31));
        releaseDue();
        assertThat(balance(userId).available()).isEqualTo(POINTS_PER_20_USD);

        createRedemption(userId, optionId, newKey())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("REDEMPTION_NOT_ELIGIBLE"));
        mockMvc.perform(get("/api/v1/redemptions/eligibility").with(userJwt(userId)))
                .andExpect(jsonPath("$.reasons").value(org.hamcrest.Matchers.contains("ACCOUNT_TOO_NEW",
                        "INSUFFICIENT_MATURED_POINTS")))
                .andExpect(jsonPath("$.eligibleFrom").isNotEmpty());

        clock.advance(Duration.ofDays(15));
        createRedemption(userId, optionId, newKey()).andExpect(status().isCreated());
    }

    @Test
    void create_shouldBeIdempotent_perKey() throws Exception {
        UUID userId = readyUser(1);
        UUID optionId = createOption(5_000, "5.00");
        UUID otherOptionId = createOption(6_000, "6.00");
        String key = newKey();

        MockHttpServletResponse first = createRedemption(userId, optionId, key)
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist(IdempotencyService.REPLAYED_HEADER))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.pointsCost").value(5_000))
                .andReturn().getResponse();
        String redemptionId = JsonPath.read(first.getContentAsString(), "$.id");
        assertThat(first.getHeader("Location")).isEqualTo("/api/v1/redemptions/" + redemptionId);

        createRedemption(userId, optionId, key)
                .andExpect(status().isCreated())
                .andExpect(header().string(IdempotencyService.REPLAYED_HEADER, "true"))
                .andExpect(header().string("Location", "/api/v1/redemptions/" + redemptionId))
                .andExpect(jsonPath("$.id").value(redemptionId));
        createRedemption(userId, otherOptionId, key)
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("IDEMPOTENCY_KEY_REUSED"));
        createRedemption(userId, optionId, newKey())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("REDEMPTION_LIMIT_EXCEEDED"));
        mockMvc.perform(post("/api/v1/redemptions").with(userJwt(userId)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"optionId\":\"" + optionId + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("IDEMPOTENCY_KEY_REQUIRED"));

        assertThat(redemptionCount(userId)).isEqualTo(1);
        assertThat(balance(userId).reserved()).isEqualTo(5_000);
        assertThat(balance(userId).available()).isEqualTo(POINTS_PER_20_USD - 5_000);
        mockMvc.perform(get("/api/v1/redemptions").with(userJwt(userId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].optionId").value(optionId.toString()))
                .andExpect(jsonPath("$.content[0].voucherCode").doesNotExist());
    }

    @Test
    void create_shouldReserveOnce_whenTenParallelRequestsUseDistinctKeys() throws Exception {
        UUID userId = readyUser(1);
        UUID optionId = createOption(5_000, "5.00");

        ExecutorService executor = Executors.newFixedThreadPool(PARALLEL_CREATES);
        List<MockHttpServletResponse> responses = new ArrayList<>();
        try {
            CyclicBarrier barrier = new CyclicBarrier(PARALLEL_CREATES);
            List<Future<MockHttpServletResponse>> futures = new ArrayList<>();
            for (int i = 0; i < PARALLEL_CREATES; i++) {
                String key = newKey();
                futures.add(executor.submit(() -> {
                    barrier.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                    return createRedemption(userId, optionId, key).andReturn().getResponse();
                }));
            }
            for (Future<MockHttpServletResponse> future : futures) {
                responses.add(future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            }
        } finally {
            executor.shutdownNow();
        }

        assertThat(responses).filteredOn(r -> r.getStatus() == 201).hasSize(1);
        for (MockHttpServletResponse response : responses) {
            if (response.getStatus() != 201) {
                assertThat(response.getStatus()).isEqualTo(409);
                assertThat(response.getContentAsString()).contains("REDEMPTION_LIMIT_EXCEEDED");
            }
        }
        assertThat(redemptionCount(userId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM lottery.points_transactions t"
                + " JOIN lottery.redemption_requests r ON r.id = t.reference_id"
                + " WHERE r.user_id = ? AND t.type = 'REDEMPTION_RESERVE'", Long.class, userId)).isEqualTo(1);
        assertThat(balance(userId).reserved()).isEqualTo(5_000);
    }

    @Test
    void create_shouldReturn403CapExceeded_whenDailyCapWouldBeExceeded() throws Exception {
        UUID userId = readyUser(5);
        UUID bigOptionId = createOption(30_000, "30.00");
        String redemptionId = createdRedemptionId(userId, bigOptionId);
        decide(redemptionId, "approve", "{\"voucherCode\":\"CODE-1234-5678\"}", adminId).andExpect(status().isOk());

        createRedemption(userId, bigOptionId, newKey())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("REDEMPTION_CAP_EXCEEDED"));
        mockMvc.perform(get("/api/v1/redemptions/eligibility").with(userJwt(userId)))
                .andExpect(jsonPath("$.remainingDailyPoints").value(20_000))
                .andExpect(jsonPath("$.remainingWeeklyPoints").value(70_000));
    }

    @Test
    void approve_shouldSettleReservedPoints_andRevealVoucherToOwnerOnly() throws Exception {
        UUID userId = readyUser(1);
        UUID optionId = createOption(5_000, "5.00");
        String redemptionId = createdRedemptionId(userId, optionId);
        long sinkBefore = payoutSinkBalance();

        decide(redemptionId, "approve", "{\"voucherCode\":\"CODE-1234-5678\"}", userId)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("SELF_ACTION_FORBIDDEN"));
        decide(redemptionId, "approve", "{\"adminNote\":\"no code\"}", adminId)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
        decide(redemptionId, "approve", "{\"voucherCode\":\"CODE-1234-5678\",\"adminNote\":\"sent\"}", adminId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.voucherCode").value("****5678"))
                .andExpect(jsonPath("$.decidedBy").value(adminId.toString()))
                .andExpect(jsonPath("$.userStats.approvedConversions").value(1));

        assertThat(balance(userId).reserved()).isZero();
        assertThat(balance(userId).available()).isEqualTo(POINTS_PER_20_USD - 5_000);
        assertThat(payoutSinkBalance() - sinkBefore).isEqualTo(5_000);
        mockMvc.perform(get("/api/v1/redemptions").with(userJwt(userId)))
                .andExpect(jsonPath("$.content[0].status").value("APPROVED"))
                .andExpect(jsonPath("$.content[0].voucherCode").value("CODE-1234-5678"));
        mockMvc.perform(get("/api/v1/admin/redemptions").param("status", "APPROVED").param("sort", "createdAt,desc")
                        .param("size", "100").with(adminJwt(adminId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[?(@.id == '" + redemptionId + "')].voucherCode")
                        .value("****5678"));
        mockMvc.perform(get("/api/v1/admin/redemptions/{id}", redemptionId).with(adminJwt(adminId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.voucherCode").value("CODE-1234-5678"))
                .andExpect(jsonPath("$.phoneVerified").value(true));
        assertThat(auditActions(redemptionId)).containsExactlyInAnyOrder("REDEMPTION_APPROVE", "VOUCHER_VIEW");
        decide(redemptionId, "reject", "{\"reason\":\"late\"}", adminId)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("INVALID_REDEMPTION_STATE"));
    }

    @Test
    void approve_shouldAcceptAdminNoteOfMaximumLength_andKeepItOutOfTheAuditReason() throws Exception {
        UUID userId = readyUser(1);
        UUID optionId = createOption(5_000, "5.00");
        String redemptionId = createdRedemptionId(userId, optionId);
        String note = "n".repeat(1000);

        decide(redemptionId, "approve", "{\"voucherCode\":\"CODE-1234-5678\",\"adminNote\":\"" + note + "\"}",
                adminId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.adminNote").value(note));

        assertThat(jdbcTemplate.queryForObject("SELECT reason IS NULL FROM lottery.admin_audit_log"
                + " WHERE entity_type = 'REDEMPTION' AND entity_id = ?::uuid AND action = 'REDEMPTION_APPROVE'",
                Boolean.class, redemptionId)).isTrue();
        assertThat(jdbcTemplate.queryForObject("SELECT after_state ->> 'adminNote' FROM lottery.admin_audit_log"
                + " WHERE entity_type = 'REDEMPTION' AND entity_id = ?::uuid AND action = 'REDEMPTION_APPROVE'",
                String.class, redemptionId)).isEqualTo(note);
    }

    @Test
    void reject_shouldRestoreAvailablePoints() throws Exception {
        UUID userId = readyUser(1);
        UUID optionId = createOption(5_000, "5.00");
        String redemptionId = createdRedemptionId(userId, optionId);
        assertThat(balance(userId).available()).isEqualTo(POINTS_PER_20_USD - 5_000);

        decide(redemptionId, "reject", "{\"reason\":\"card out of stock\"}", userId)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("SELF_ACTION_FORBIDDEN"));
        decide(redemptionId, "reject", "{\"reason\":\"card out of stock\"}", adminId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"))
                .andExpect(jsonPath("$.rejectionReason").value("card out of stock"));

        assertThat(balance(userId).available()).isEqualTo(POINTS_PER_20_USD);
        assertThat(balance(userId).reserved()).isZero();
        mockMvc.perform(get("/api/v1/redemptions").with(userJwt(userId)))
                .andExpect(jsonPath("$.content[0].status").value("REJECTED"))
                .andExpect(jsonPath("$.content[0].rejectionReason").value("card out of stock"));
    }

    @Test
    void cancel_shouldReleasePoints_forOwnerOnly() throws Exception {
        UUID userId = readyUser(1);
        UUID optionId = createOption(5_000, "5.00");
        String redemptionId = createdRedemptionId(userId, optionId);

        mockMvc.perform(post("/api/v1/redemptions/{id}/cancel", redemptionId).with(userJwt(newUser())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("REDEMPTION_NOT_FOUND"));
        mockMvc.perform(post("/api/v1/redemptions/{id}/cancel", redemptionId).with(userJwt(userId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.decidedAt").isNotEmpty());
        mockMvc.perform(post("/api/v1/redemptions/{id}/cancel", redemptionId).with(userJwt(userId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("INVALID_REDEMPTION_STATE"));

        assertThat(balance(userId).available()).isEqualTo(POINTS_PER_20_USD);
        assertThat(jdbcTemplate.queryForObject("SELECT decided_by IS NULL FROM lottery.redemption_requests"
                + " WHERE id = ?::uuid", Boolean.class, redemptionId)).isTrue();
        assertThat(redemptionRepository.findById(UUID.fromString(redemptionId)).orElseThrow().getStatus())
                .isEqualTo(RedemptionStatus.CANCELLED);
    }

    @Test
    void create_shouldReturn403ReauthRequired_withoutConsumingKey_whenAuthTimeIsStale() throws Exception {
        UUID userId = readyUser(1);
        UUID optionId = createOption(5_000, "5.00");
        String key = newKey();
        RequestPostProcessor staleJwt = jwt().jwt(j -> j.subject(userId.toString())
                        .claim("auth_time", clock.instant().minus(Duration.ofMinutes(10)).getEpochSecond()))
                .authorities(new SimpleGrantedAuthority("ROLE_USER"));

        mockMvc.perform(post("/api/v1/redemptions").with(staleJwt).header(IdempotencyService.HEADER, key)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"optionId\":\"" + optionId + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("REAUTH_REQUIRED"));

        createRedemption(userId, optionId, key)
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist(IdempotencyService.REPLAYED_HEADER));
    }

    @Test
    void create_shouldReleaseKey_whenBusinessRuleFails_soTheClientCanRetry() throws Exception {
        UUID userId = readyUser(1);
        UUID expensiveOptionId = createOption(20_000, "20.00");
        String key = newKey();

        createRedemption(userId, expensiveOptionId, key)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INSUFFICIENT_POINTS"));

        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM lottery.idempotency_keys WHERE user_id = ?",
                Long.class, userId)).isZero();
        assertThat(redemptionCount(userId)).isZero();
    }

    @Test
    void create_shouldReturn409InProgress_forFreshClaim_andReclaimStaleClaim() throws Exception {
        UUID userId = readyUser(1);
        UUID optionId = createOption(5_000, "5.00");
        String key = newKey();
        UUID claimId = UUID.randomUUID();
        // a claim whose request is still running (or crashed after the claim committed)
        jdbcTemplate.update("INSERT INTO lottery.idempotency_keys (id, user_id, scope, idem_key, request_fingerprint,"
                + " status, created_at, expires_at) VALUES (?, ?, 'REDEMPTION_CREATE', ?, ?, 'IN_PROGRESS', ?, ?)",
                claimId, userId, key, IdempotencyService.fingerprint(optionId.toString()),
                Timestamp.from(clock.instant()), Timestamp.from(clock.instant().plus(Duration.ofHours(24))));

        createRedemption(userId, optionId, key)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("IDEMPOTENCY_IN_PROGRESS"));
        assertThat(redemptionCount(userId)).isZero();

        clock.advance(Duration.ofMinutes(3));
        createRedemption(userId, optionId, key)
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist(IdempotencyService.REPLAYED_HEADER));
        // the reclaim gave the claim a new id; the stale claim id is gone
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM lottery.idempotency_keys WHERE id = ?",
                Long.class, claimId)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM lottery.idempotency_keys WHERE user_id = ?"
                + " AND scope = ? AND idem_key = ?", String.class, userId, SCOPE, key)).isEqualTo("COMPLETED");
        createRedemption(userId, optionId, key)
                .andExpect(status().isCreated())
                .andExpect(header().string(IdempotencyService.REPLAYED_HEADER, "true"));
    }

    /**
     * A request that stalls past the in-progress timeout and fails afterwards must not release the claim that a retry
     * reclaimed in the meantime: the retry completes, and a further retry replays its response.
     */
    @Test
    void reclaimedClaim_shouldSurviveLateReleaseByTheStalledOriginalRequest() {
        UUID userId = newUser();
        String key = newKey();
        String fingerprint = IdempotencyService.fingerprint("stalled request");
        Proceed original = (Proceed) idempotencyService.claim(userId, SCOPE, key, fingerprint);
        clock.advance(Duration.ofMinutes(3));
        Proceed reclaimed = (Proceed) idempotencyService.claim(userId, SCOPE, key, fingerprint);

        idempotencyService.release(original.claimId());
        tx.executeWithoutResult(status -> idempotencyService.complete(reclaimed.claimId(), 201, "{}", "/done"));

        assertThat(jdbcTemplate.queryForObject("SELECT status FROM lottery.idempotency_keys WHERE user_id = ?"
                + " AND scope = ? AND idem_key = ?", String.class, userId, SCOPE, key)).isEqualTo("COMPLETED");
        assertThat(idempotencyService.claim(userId, SCOPE, key, fingerprint))
                .isEqualTo(new Replay(201, "{}", "/done"));
        // the stalled request, had it reached complete instead, would have been rolled back
        assertThatThrownBy(() -> tx.executeWithoutResult(
                status -> idempotencyService.complete(original.claimId(), 201, "{}", "/stale")))
                .isInstanceOf(IdempotencyRequestInProgressException.class);
    }

    @Test
    void purgeExpired_shouldDeleteOnlyExpiredKeys_andExpiredKeyCanBeReused() throws Exception {
        UUID userId = readyUser(1);
        UUID optionId = createOption(5_000, "5.00");
        String expiredKey = newKey();
        String liveKey = newKey();
        insertCompletedKey(userId, expiredKey, clock.instant().minus(Duration.ofMinutes(1)));
        insertCompletedKey(userId, liveKey, clock.instant().plus(Duration.ofHours(1)));

        // an expired key is deleted by the claim itself and runs as a new request
        createRedemption(userId, optionId, expiredKey)
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist(IdempotencyService.REPLAYED_HEADER));

        clock.advance(Duration.ofHours(2));
        idempotencyService.purgeExpired(clock.instant().minus(Duration.ofMinutes(30)));

        assertThat(jdbcTemplate.queryForList("SELECT idem_key FROM lottery.idempotency_keys WHERE user_id = ?",
                String.class, userId)).containsExactly(expiredKey);
        idempotencyService.purgeExpired(clock.instant().plus(Duration.ofDays(2)));
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM lottery.idempotency_keys WHERE user_id = ?",
                Long.class, userId)).isZero();
    }

    // --- helpers -------------------------------------------------------------------------------------------------

    /** A user with {@code credits} × 20 USD BitLabs credits at the current clock (still pending, phone unverified). */
    private UUID earningUser(int credits) throws Exception {
        UUID userId = newUser();
        String phone = "+38067" + String.format("%07d", Math.floorMod(userId.getLeastSignificantBits(), 10_000_000L));
        jdbcTemplate.update("UPDATE lottery.user_profiles SET phone = ? WHERE user_id = ?", phone, userId);
        String uid = bitlabsUid(userId);
        for (int i = 0; i < credits; i++) {
            bitlabsCallback(credit(uid, uniqueTx(), "20.00")).andExpect(status().isOk());
        }
        return userId;
    }

    /** Eligible user: phone verified, account and credits older than 45 days, credits released. */
    private UUID readyUser(int credits) throws Exception {
        UUID userId = earningUser(credits);
        clock.advance(PAST_ELIGIBILITY);
        releaseDue();
        verifyPhone(userId);
        // From the second credit on, the level bonus is on top of the base reward
        assertThat(balance(userId).available()).isEqualTo(conversionRepository.sumEarnedPoints(userId))
                .isGreaterThanOrEqualTo(credits * POINTS_PER_20_USD);
        return userId;
    }

    private void verifyPhone(UUID userId) throws Exception {
        mockMvc.perform(put("/api/v1/admin/users/{userId}/phone-verification", userId).with(adminJwt(adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"verified\":true,\"reason\":\"verified by phone call\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.phoneVerified").value(true));
    }

    private UUID createOption(long pointsCost, String faceValueUsd) throws Exception {
        String code = "IT_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16).toUpperCase();
        String body = "{\"code\":\"" + code + "\",\"title\":\"Gift card " + faceValueUsd + " USD\","
                + "\"description\":null,\"pointsCost\":" + pointsCost + ",\"faceValue\":" + faceValueUsd + ","
                + "\"faceCurrency\":\"USD\",\"imageUrl\":null,\"active\":true,\"sortOrder\":0}";
        String response = mockMvc.perform(post("/api/v1/admin/redemption-options").with(adminJwt(adminId))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(JsonPath.read(response, "$.id"));
    }

    private ResultActions createRedemption(UUID userId, UUID optionId, String key) throws Exception {
        return mockMvc.perform(post("/api/v1/redemptions").with(userJwt(userId))
                .header(IdempotencyService.HEADER, key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"optionId\":\"" + optionId + "\"}"));
    }

    private String createdRedemptionId(UUID userId, UUID optionId) throws Exception {
        String response = createRedemption(userId, optionId, newKey())
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(response, "$.id");
    }

    private ResultActions decide(String redemptionId, String action, String body, UUID actor) throws Exception {
        return mockMvc.perform(put("/api/v1/admin/redemptions/{id}/" + action, redemptionId).with(adminJwt(actor))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }

    private void insertCompletedKey(UUID userId, String key, java.time.Instant expiresAt) {
        jdbcTemplate.update("INSERT INTO lottery.idempotency_keys (id, user_id, scope, idem_key, request_fingerprint,"
                + " status, response_status, response_body, created_at, expires_at)"
                + " VALUES (?, ?, 'REDEMPTION_CREATE', ?, 'x', 'COMPLETED', 201, '{}', ?, ?)",
                UUID.randomUUID(), userId, key, Timestamp.from(expiresAt.minus(Duration.ofHours(24))),
                Timestamp.from(expiresAt));
    }

    private long redemptionCount(UUID userId) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM lottery.redemption_requests WHERE user_id = ?",
                Long.class, userId);
    }

    private long payoutSinkBalance() {
        return jdbcTemplate.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM lottery.points_ledger_entries"
                + " WHERE account_id = ?", Long.class, SystemAccounts.REDEMPTION_PAYOUT_ID);
    }

    private List<String> auditActions(String redemptionId) {
        return jdbcTemplate.queryForList("SELECT action FROM lottery.admin_audit_log WHERE entity_type = 'REDEMPTION'"
                + " AND entity_id = ?::uuid", String.class, redemptionId);
    }
}
