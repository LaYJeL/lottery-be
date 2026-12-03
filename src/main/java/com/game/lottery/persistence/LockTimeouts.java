package com.game.lottery.persistence;

import com.game.lottery.config.DbProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Bounds lock waits: every transaction that takes row or advisory locks calls {@link #apply()} first, so no request
 * waits on a lock longer than {@code app.db.lock-timeout}. A timeout surfaces as
 * {@code PessimisticLockingFailureException} (SQLState 55P03), mapped to 409 {@code CONCURRENT_UPDATE}.
 */
@Component
@RequiredArgsConstructor
public class LockTimeouts {

    private final JdbcTemplate jdbcTemplate;
    private final DbProperties dbProperties;

    /** Runs {@code SET LOCAL lock_timeout} on the current transaction's connection (requires a transaction). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void apply() {
        long millis = dbProperties.getLockTimeout().toMillis();
        // SET does not accept bind parameters; the value is a number we format ourselves.
        jdbcTemplate.execute("SET LOCAL lock_timeout = '" + millis + "ms'");
    }
}
