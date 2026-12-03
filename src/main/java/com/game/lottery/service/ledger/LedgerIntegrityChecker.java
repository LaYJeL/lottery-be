package com.game.lottery.service.ledger;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Runs the ledger invariant checks I1–I7 of spec 6.2; each query must return zero rows. Used by every integration
 * test's teardown and by the nightly {@code LedgerIntegrityJob}. Violations are logged at ERROR with the offending
 * rows and counted in {@code ledger.integrity.violations}.
 */
@Slf4j
@Component
public class LedgerIntegrityChecker {

    static final String VIOLATIONS_METRIC = "ledger.integrity.violations";
    private static final int MAX_ROWS_REPORTED = 50;

    /** Invariant name → SQL (copied verbatim from spec 6.2). */
    static final Map<String, String> CHECKS = buildChecks();

    private final JdbcTemplate jdbcTemplate;
    private final MeterRegistry meterRegistry;

    public LedgerIntegrityChecker(JdbcTemplate jdbcTemplate, ObjectProvider<MeterRegistry> meterRegistry) {
        this.jdbcTemplate = jdbcTemplate;
        this.meterRegistry = meterRegistry.getIfAvailable(() -> Metrics.globalRegistry);
    }

    /** One failed check with (up to {@value #MAX_ROWS_REPORTED}) offending rows. */
    public record Violation(String check, List<String> rows) {
    }

    /** Runs all checks; returns the violations (empty = ledger consistent). */
    @Transactional(readOnly = true)
    public List<Violation> run() {
        List<Violation> violations = new ArrayList<>();
        for (Map.Entry<String, String> check : CHECKS.entrySet()) {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(check.getValue());
            if (!rows.isEmpty()) {
                List<String> described = rows.stream().limit(MAX_ROWS_REPORTED).map(Map::toString)
                        .collect(Collectors.toList());
                violations.add(new Violation(check.getKey(), described));
                meterRegistry.counter(VIOLATIONS_METRIC, "check", check.getKey()).increment(rows.size());
                log.error("Ledger integrity violation check={} count={} rows={}", check.getKey(), rows.size(),
                        described);
            }
        }
        if (violations.isEmpty()) {
            log.debug("Ledger integrity check passed");
        }
        return violations;
    }

    private static Map<String, String> buildChecks() {
        Map<String, String> checks = new LinkedHashMap<>();
        checks.put("I1-unbalanced-transactions", """
                SELECT transaction_id FROM lottery.points_ledger_entries GROUP BY transaction_id
                HAVING SUM(amount) <> 0 OR COUNT(*) < 2""");
        checks.put("I1-transactions-without-entries", """
                SELECT t.id FROM lottery.points_transactions t
                LEFT JOIN lottery.points_ledger_entries e ON e.transaction_id = t.id WHERE e.id IS NULL""");
        checks.put("I2-system-account-signs", """
                SELECT a.type, SUM(e.amount) FROM lottery.points_ledger_entries e
                JOIN lottery.points_accounts a ON a.id = e.account_id
                WHERE a.user_id IS NULL GROUP BY a.type
                HAVING (a.type = 'SYSTEM_ISSUANCE' AND SUM(e.amount) > 0)
                    OR (a.type = 'SYSTEM_REDEMPTION_PAYOUT' AND SUM(e.amount) < 0)""");
        checks.put("I2-global-sum", """
                SELECT SUM(amount) FROM lottery.points_ledger_entries HAVING COALESCE(SUM(amount), 0) <> 0""");
        checks.put("I3-cached-balances", """
                SELECT a.id FROM lottery.points_accounts a
                LEFT JOIN (SELECT account_id, SUM(amount) s FROM lottery.points_ledger_entries GROUP BY account_id) e
                       ON e.account_id = a.id
                WHERE a.user_id IS NOT NULL AND a.balance <> COALESCE(e.s, 0)""");
        checks.put("I4-debt-implies-empty-available", """
                SELECT d.user_id FROM lottery.points_accounts d
                JOIN lottery.points_accounts av ON av.user_id = d.user_id AND av.type = 'USER_AVAILABLE'
                WHERE d.type = 'USER_DEBT' AND d.balance < 0 AND av.balance > 0""");
        checks.put("I7a-pending-balance", """
                SELECT a.user_id FROM lottery.points_accounts a
                LEFT JOIN (SELECT user_id, SUM(reward_points) s FROM lottery.conversions WHERE status = 'PENDING'
                           GROUP BY user_id) p ON p.user_id = a.user_id
                WHERE a.type = 'USER_PENDING' AND a.balance <> COALESCE(p.s, 0)""");
        checks.put("I7a-pending-without-account", """
                SELECT DISTINCT c.user_id FROM lottery.conversions c
                WHERE c.status = 'PENDING' AND c.reward_points > 0
                  AND NOT EXISTS (SELECT 1 FROM lottery.points_accounts a
                                  WHERE a.user_id = c.user_id AND a.type = 'USER_PENDING')""");
        checks.put("I7b-conversion-transactions", """
                SELECT c.id, c.status FROM lottery.conversions c
                CROSS JOIN LATERAL (
                    SELECT bool_or(t.idempotency_key = 'conv:' || c.id || ':c' || c.cycle || ':credit')   AS has_credit,
                           bool_or(t.idempotency_key = 'conv:' || c.id || ':c' || c.cycle || ':release')  AS has_release,
                           bool_or(t.idempotency_key = 'conv:' || c.id || ':c' || c.cycle || ':reversal') AS has_reversal
                    FROM lottery.points_transactions t
                    WHERE t.reference_type = 'CONVERSION' AND t.reference_id = c.id) x
                WHERE c.reward_points > 0 AND NOT (CASE c.status
                    WHEN 'PENDING'  THEN COALESCE(x.has_credit, FALSE) AND NOT COALESCE(x.has_release, FALSE)
                                         AND NOT COALESCE(x.has_reversal, FALSE)
                    WHEN 'APPROVED' THEN COALESCE(x.has_credit, FALSE) AND COALESCE(x.has_release, FALSE)
                                         AND NOT COALESCE(x.has_reversal, FALSE)
                    WHEN 'REVERSED' THEN NOT COALESCE(x.has_credit, FALSE) OR COALESCE(x.has_reversal, FALSE)
                    ELSE NOT COALESCE(x.has_credit, FALSE)
                END)""");
        checks.put("I7c-credit-amount", """
                SELECT c.id FROM lottery.conversions c
                JOIN lottery.points_transactions t ON t.reference_type = 'CONVERSION' AND t.reference_id = c.id
                     AND t.idempotency_key = 'conv:' || c.id || ':c' || c.cycle || ':credit'
                JOIN lottery.points_ledger_entries e ON e.transaction_id = t.id
                JOIN lottery.points_accounts a ON a.id = e.account_id AND a.type = 'USER_PENDING'
                WHERE e.amount <> c.reward_points""");
        checks.put("I7d-redemption-transactions", """
                SELECT r.id, r.status FROM lottery.redemption_requests r
                CROSS JOIN LATERAL (
                    SELECT bool_or(t.idempotency_key = 'red:' || r.id || ':reserve') AS has_reserve,
                           bool_or(t.idempotency_key = 'red:' || r.id || ':fulfill') AS has_fulfill,
                           bool_or(t.idempotency_key = 'red:' || r.id || ':release') AS has_release
                    FROM lottery.points_transactions t
                    WHERE t.reference_type = 'REDEMPTION' AND t.reference_id = r.id) x
                WHERE NOT (CASE r.status
                    WHEN 'PENDING'  THEN COALESCE(x.has_reserve, FALSE) AND NOT COALESCE(x.has_fulfill, FALSE)
                                         AND NOT COALESCE(x.has_release, FALSE)
                    WHEN 'APPROVED' THEN COALESCE(x.has_reserve, FALSE) AND COALESCE(x.has_fulfill, FALSE)
                                         AND NOT COALESCE(x.has_release, FALSE)
                    ELSE COALESCE(x.has_reserve, FALSE) AND COALESCE(x.has_release, FALSE)
                         AND NOT COALESCE(x.has_fulfill, FALSE)
                END)""");
        checks.put("I7d-redemption-amounts", """
                SELECT r.id FROM lottery.redemption_requests r
                JOIN lottery.points_transactions t ON t.reference_type = 'REDEMPTION' AND t.reference_id = r.id
                JOIN lottery.points_ledger_entries e ON e.transaction_id = t.id
                JOIN lottery.points_accounts a ON a.id = e.account_id AND a.type = 'USER_REDEEM_RESERVED'
                WHERE abs(e.amount) <> r.points_cost""");
        checks.put("I7d-reserved-balance", """
                SELECT a.user_id FROM lottery.points_accounts a
                LEFT JOIN (SELECT user_id, SUM(points_cost) s FROM lottery.redemption_requests WHERE status = 'PENDING'
                           GROUP BY user_id) p ON p.user_id = a.user_id
                WHERE a.type = 'USER_REDEEM_RESERVED' AND a.balance <> COALESCE(p.s, 0)""");
        return checks;
    }
}
