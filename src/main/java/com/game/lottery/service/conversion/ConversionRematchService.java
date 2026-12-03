package com.game.lottery.service.conversion;

import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.persistence.LockTimeouts;
import com.game.lottery.repository.AdvertiserNetworkRepository;
import com.game.lottery.service.conversion.ConversionStateResolver.Resolution;
import com.game.lottery.service.conversion.ConversionStateResolver.Result;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.MultiGauge;
import io.micrometer.core.instrument.Tags;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Nightly re-match sweep (spec 7.6.3): every conversion reference with a REVERSAL/REINSTATEMENT event in the last 90
 * days whose conversion exists is resolved again, each in its own transaction under the reference's advisory lock.
 * Normally {@code NO_CHANGE}; it repairs anything a crash or bug left behind. Also refreshes the gauge
 * {@code postback.unmatched_events} (events older than 7 days without a conversion, per network). Both queries are
 * bounded by the same 90-day {@link #LOOKBACK} (index {@code idx_conversion_events_received_at}), so a run never
 * rescans the whole event history; an unmatched event drops out of the gauge once it is older than the lookback.
 */
@Slf4j
@Service
public class ConversionRematchService {

    static final String UNMATCHED_GAUGE = "postback.unmatched_events";
    static final Duration LOOKBACK = Duration.ofDays(90);
    static final Duration UNMATCHED_AFTER = Duration.ofDays(7);

    private static final String REFERENCES_SQL = """
            SELECT DISTINCT e.network_id, e.conversion_ref FROM lottery.conversion_events e
            WHERE e.kind IN ('REVERSAL', 'REINSTATEMENT') AND e.received_at >= ?
              AND EXISTS (SELECT 1 FROM lottery.conversions c
                          WHERE c.network_id = e.network_id AND c.external_txn_id = e.conversion_ref)
            """;
    private static final String UNMATCHED_SQL = """
            SELECT n.code, count(*) AS events FROM lottery.conversion_events e
            JOIN lottery.advertiser_networks n ON n.id = e.network_id
            WHERE e.received_at >= ? AND e.received_at < ?
              AND NOT EXISTS (SELECT 1 FROM lottery.conversions c
                              WHERE c.network_id = e.network_id AND c.external_txn_id = e.conversion_ref)
            GROUP BY n.code
            """;

    /** Outcome of one sweep. */
    public record RematchRunResult(int checked, int changed, int failed, Map<String, Long> unmatchedByNetwork) {
    }

    private record Reference(UUID networkId, String conversionRef) {
    }

    private final AdvertiserNetworkRepository networkRepository;
    private final ConversionStateResolver stateResolver;
    private final ConversionLocks conversionLocks;
    private final LockTimeouts lockTimeouts;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final MultiGauge unmatchedGauge;

    public ConversionRematchService(AdvertiserNetworkRepository networkRepository,
            ConversionStateResolver stateResolver, ConversionLocks conversionLocks, LockTimeouts lockTimeouts,
            JdbcTemplate jdbcTemplate, PlatformTransactionManager transactionManager,
            ObjectProvider<MeterRegistry> meterRegistry) {
        this.networkRepository = networkRepository;
        this.stateResolver = stateResolver;
        this.conversionLocks = conversionLocks;
        this.lockTimeouts = lockTimeouts;
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.unmatchedGauge = MultiGauge.builder(UNMATCHED_GAUGE)
                .register(meterRegistry.getIfAvailable(() -> Metrics.globalRegistry));
    }

    public RematchRunResult run(Instant now) {
        List<Reference> references = jdbcTemplate.query(REFERENCES_SQL,
                (rs, i) -> new Reference(rs.getObject("network_id", UUID.class), rs.getString("conversion_ref")),
                utc(now.minus(LOOKBACK)));
        Map<UUID, AdvertiserNetwork> networks = new HashMap<>();
        int changed = 0;
        int failed = 0;
        for (Reference reference : references) {
            try {
                AdvertiserNetwork network = networks.computeIfAbsent(reference.networkId(),
                        id -> networkRepository.findById(id).orElseThrow());
                Resolution resolution = transactionTemplate.execute(status -> {
                    lockTimeouts.apply();
                    conversionLocks.lockReference(network.getId(), reference.conversionRef());
                    return stateResolver.resolve(network, reference.conversionRef(), now, null);
                });
                if (resolution != null && resolution.result() != Result.NO_CHANGE
                        && resolution.result() != Result.UNMATCHED) {
                    changed++;
                    log.warn("Re-match changed a conversion conversionId={} result={}", resolution.conversionId(),
                            resolution.result());
                }
            } catch (RuntimeException ex) {
                failed++;
                log.error("Re-match failed networkId={} ref={}", reference.networkId(), reference.conversionRef(), ex);
            }
        }
        Map<String, Long> unmatched = refreshUnmatchedGauge(now);
        log.info("Conversion re-match checked={} changed={} failed={} unmatchedEvents={}", references.size(), changed,
                failed, unmatched);
        return new RematchRunResult(references.size(), changed, failed, unmatched);
    }

    private Map<String, Long> refreshUnmatchedGauge(Instant now) {
        Map<String, Long> unmatched = new HashMap<>();
        jdbcTemplate.query(UNMATCHED_SQL, rs -> {
            unmatched.put(rs.getString("code"), rs.getLong("events"));
        }, utc(now.minus(LOOKBACK)), utc(now.minus(UNMATCHED_AFTER)));
        List<MultiGauge.Row<?>> rows = unmatched.entrySet().stream()
                .<MultiGauge.Row<?>>map(e -> MultiGauge.Row.of(Tags.of("network", e.getKey()), e.getValue()))
                .toList();
        unmatchedGauge.register(rows, true);
        unmatched.forEach((network, count) -> log.error("Unmatched postback events older than 7 days (within the"
                + " {}-day lookback) network={} count={}", LOOKBACK.toDays(), network, count));
        return unmatched;
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
