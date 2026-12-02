package com.game.lottery.integration;

import com.game.lottery.repository.AdvertiserNetworkRepository;
import com.game.lottery.service.UserProvisioningService;
import com.game.lottery.service.ledger.PointsAccountService;
import com.game.lottery.service.ledger.SystemAccounts;
import com.game.lottery.support.IntegrationTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Spec 12.3: the offerwall schema (018–027) applies on an empty database and enforces the ledger's append-only,
 * balance and sign rules in the database itself, independent of the application code.
 */
class LedgerSchemaIT extends IntegrationTestBase {

    private static final String APPEND_ONLY = "append-only";

    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private UserProvisioningService userProvisioningService;
    @Autowired
    private PointsAccountService pointsAccountService;
    @Autowired
    private AdvertiserNetworkRepository networkRepository;

    private TransactionTemplate tx;

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactionManager);
    }

    @Test
    void migrations_shouldApplyAllOfferwallChangesets_whenStartingFromEmptyDatabase() {
        List<String> files = jdbcTemplate.queryForList(
                "SELECT DISTINCT filename FROM public.databasechangelog", String.class);
        List<String> expected = IntStream.rangeClosed(18, 27).mapToObj(n -> String.format("/%03d-", n)).toList();

        assertThat(expected).allSatisfy(prefix -> assertThat(files).anyMatch(file -> file.contains(prefix)));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM lottery.points_accounts WHERE user_id IS NULL", Long.class)).isEqualTo(2);
        assertThat(networkRepository.findByCode("bitlabs")).isPresent();
    }

    @Test
    void ledgerEntries_shouldRejectUpdateAndDelete_always() {
        assertMutationRejected(this::insertBalancedSystemTransaction,
                "UPDATE lottery.points_ledger_entries SET amount = amount WHERE transaction_id = ?");
        assertMutationRejected(this::insertBalancedSystemTransaction,
                "DELETE FROM lottery.points_ledger_entries WHERE transaction_id = ?");
    }

    @Test
    void ledgerTransactions_shouldRejectUpdateAndDelete_always() {
        assertMutationRejected(this::insertBalancedSystemTransaction,
                "UPDATE lottery.points_transactions SET description = 'x' WHERE id = ?");
        assertMutationRejected(this::insertBalancedSystemTransaction,
                "DELETE FROM lottery.points_transactions WHERE id = ?");
    }

    @Test
    void conversionEvents_shouldRejectUpdateAndDelete_always() {
        assertMutationRejected(this::insertConversionEvent,
                "UPDATE lottery.conversion_events SET raw_type = 'x' WHERE id = ?");
        assertMutationRejected(this::insertConversionEvent, "DELETE FROM lottery.conversion_events WHERE id = ?");
    }

    @Test
    void conversionStatusHistory_shouldRejectUpdateAndDelete_always() {
        // Committed up front: a JPA-created user would not be flushed before the JDBC insert of the conversion
        UUID userId = newUser();
        assertMutationRejected(() -> insertStatusHistory(userId),
                "UPDATE lottery.conversion_status_history SET reason = 'x' WHERE id = ?");
        assertMutationRejected(() -> insertStatusHistory(userId),
                "DELETE FROM lottery.conversion_status_history WHERE id = ?");
    }

    @Test
    void adminAuditLog_shouldRejectUpdateAndDelete_always() {
        assertMutationRejected(this::insertAuditRow, "UPDATE lottery.admin_audit_log SET reason = 'x' WHERE id = ?");
        assertMutationRejected(this::insertAuditRow, "DELETE FROM lottery.admin_audit_log WHERE id = ?");
    }

    @Test
    void unbalancedTransaction_shouldFailAtCommit_whenInsertedDirectly() {
        UUID transactionId = UUID.randomUUID();

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            insertTransaction(transactionId);
            insertEntry(transactionId, SystemAccounts.ISSUANCE_ID, -10);
            // The check is a deferred constraint trigger: the statement itself succeeds
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM lottery.points_ledger_entries WHERE transaction_id = ?", Long.class,
                    transactionId)).isEqualTo(1);
        })).hasStackTraceContaining("Unbalanced points transaction");

        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM lottery.points_transactions WHERE id = ?",
                Long.class, transactionId)).isZero();
    }

    @ParameterizedTest
    @CsvSource({ "USER_PENDING, -1", "USER_AVAILABLE, -1", "USER_REDEEM_RESERVED, -1", "USER_DEBT, 1" })
    void userAccounts_shouldRejectWrongSignedBalance_whenUpdatedDirectly(String type, long balance) {
        UUID userId = newUser();
        pointsAccountService.ensureUserAccounts(userId);

        inRolledBackTransaction(() -> assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE lottery.points_accounts SET balance = ? WHERE user_id = ? AND type = ?", balance, userId, type))
                .isInstanceOf(DataAccessException.class)
                .hasStackTraceContaining("ck_points_accounts_balance_sign"));
    }

    @ParameterizedTest
    @ValueSource(strings = { "SYSTEM_ISSUANCE", "SYSTEM_REDEMPTION_PAYOUT" })
    void systemAccounts_shouldKeepZeroCachedBalance_whenUpdatedDirectly(String type) {
        inRolledBackTransaction(() -> assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE lottery.points_accounts SET balance = 5 WHERE user_id IS NULL AND type = ?", type))
                .isInstanceOf(DataAccessException.class)
                .hasStackTraceContaining("ck_points_accounts_balance_sign"));
    }

    @Test
    void redemptionRequests_shouldRejectSelfDecision_whenDecidedByOwner() {
        UUID userId = newUser();

        inRolledBackTransaction(() -> {
            UUID optionId = insertRedemptionOption();
            assertThatThrownBy(() -> jdbcTemplate.update("""
                    INSERT INTO lottery.redemption_requests
                        (id, user_id, option_id, points_cost, face_value, face_currency, status, decided_by, decided_at)
                    VALUES (?, ?, ?, 1000, 1.00, 'USD', 'REJECTED', ?, now())""",
                    UUID.randomUUID(), userId, optionId, userId))
                    .isInstanceOf(DataAccessException.class)
                    .hasStackTraceContaining("ck_redemption_requests_not_self");
        });
    }

    // ---------------------------------------------------------------------------------------------------------

    /** Runs {@code setup} (returning the row id) and expects {@code mutationSql} on that row to raise; rolls back. */
    private void assertMutationRejected(java.util.function.Supplier<UUID> setup, String mutationSql) {
        inRolledBackTransaction(() -> {
            UUID id = setup.get();
            assertThatThrownBy(() -> jdbcTemplate.update(mutationSql, id))
                    .isInstanceOf(DataAccessException.class)
                    .hasStackTraceContaining(APPEND_ONLY);
        });
    }

    private void inRolledBackTransaction(Runnable body) {
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            body.run();
        });
    }

    private UUID insertBalancedSystemTransaction() {
        UUID transactionId = UUID.randomUUID();
        insertTransaction(transactionId);
        insertEntry(transactionId, SystemAccounts.ISSUANCE_ID, -10);
        insertEntry(transactionId, SystemAccounts.REDEMPTION_PAYOUT_ID, 10);
        return transactionId;
    }

    private void insertTransaction(UUID transactionId) {
        jdbcTemplate.update("""
                INSERT INTO lottery.points_transactions (id, type, reference_type, reference_id, idempotency_key)
                VALUES (?, 'REDEMPTION_FULFILL', 'REDEMPTION', ?, ?)""",
                transactionId, UUID.randomUUID(), "schema-it:" + transactionId);
    }

    private void insertEntry(UUID transactionId, UUID accountId, long amount) {
        jdbcTemplate.update("""
                INSERT INTO lottery.points_ledger_entries (id, transaction_id, account_id, amount)
                VALUES (?, ?, ?, ?)""", UUID.randomUUID(), transactionId, accountId, amount);
    }

    private UUID insertConversionEvent() {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO lottery.conversion_events (id, network_id, provider_event_key, conversion_ref, kind, source)
                VALUES (?, ?, ?, ?, 'CREDIT', 'POSTBACK')""",
                id, bitlabsId(), "CREDIT:schema-it-" + id, "schema-it-" + id);
        return id;
    }

    private UUID insertStatusHistory(UUID userId) {
        UUID conversionId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO lottery.conversions (id, network_id, user_id, external_txn_id, payout_amount,
                    payout_currency, margin_applied, reward_points, status, hold_until)
                VALUES (?, ?, ?, ?, 0, 'USD', 0.3000, 0, 'UNDER_REVIEW', ?)""",
                conversionId, bitlabsId(), userId, "schema-it-" + conversionId, Timestamp.from(Instant.now()));
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO lottery.conversion_status_history (id, conversion_id, to_status, review_required, cycle)
                VALUES (?, ?, 'UNDER_REVIEW', FALSE, 0)""", id, conversionId);
        return id;
    }

    private UUID insertAuditRow() {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO lottery.admin_audit_log (id, actor_id, action, entity_type, reason)
                VALUES (?, ?, 'PHONE_VERIFICATION_OVERRIDE', 'USER', 'schema IT')""", id, UUID.randomUUID());
        return id;
    }

    private UUID insertRedemptionOption() {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO lottery.redemption_options (id, code, title, points_cost, face_value, face_currency)
                VALUES (?, ?, 'Schema IT voucher', 1000, 1.00, 'USD')""",
                id, "SCHEMA_IT_" + id.toString().replace("-", "").substring(0, 16).toUpperCase());
        return id;
    }

    private UUID bitlabsId() {
        return networkRepository.findByCode("bitlabs").orElseThrow().getId();
    }

    private UUID newUser() {
        UUID id = UUID.randomUUID();
        return userProvisioningService.ensureUserExists(Jwt.withTokenValue("token").header("alg", "none")
                .subject(id.toString()).claim("email", id + "@schema-it.test").build());
    }
}
