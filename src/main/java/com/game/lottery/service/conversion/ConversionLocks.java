package com.game.lottery.service.conversion;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Transaction-scoped advisory locks of the conversion flows (spec 6.5 steps 1–2, 7.6.1). The caller must have called
 * {@code LockTimeouts.apply()} first so the wait is bounded.
 */
@Component
@RequiredArgsConstructor
public class ConversionLocks {

    private static final String LOCK_SQL = "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))";

    private final JdbcTemplate jdbcTemplate;

    /** Serializes every event of one conversion reference: {@code networkId || ':' || conversionRef}. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockReference(UUID networkId, String conversionRef) {
        lock(networkId + ":" + conversionRef);
    }

    /** GENERIC per-user offer cap: {@code 'offer-user:' || offerId || ':' || userId}. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockOfferUser(UUID offerId, UUID userId) {
        lock("offer-user:" + offerId + ":" + userId);
    }

    private void lock(String key) {
        jdbcTemplate.query(LOCK_SQL, rs -> null, key);
    }
}
