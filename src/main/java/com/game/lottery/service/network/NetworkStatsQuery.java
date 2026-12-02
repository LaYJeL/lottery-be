package com.game.lottery.service.network;

import com.game.lottery.dto.admin.NetworkStatsDto;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Reversal statistics of networks (spec 9.2): one grouped query over the conversions created in the last 90 days for
 * all requested networks (no N+1).
 */
@Component
@RequiredArgsConstructor
public class NetworkStatsQuery {

    static final Duration WINDOW = Duration.ofDays(90);
    static final int RATE_SCALE = 4;
    static final NetworkStatsDto EMPTY = new NetworkStatsDto(0, 0, BigDecimal.ZERO.setScale(RATE_SCALE));

    private static final String SQL = """
            SELECT network_id, count(*) AS total, count(*) FILTER (WHERE status = 'REVERSED') AS reversed
            FROM lottery.conversions
            WHERE created_at >= :since AND network_id IN (:networkIds)
            GROUP BY network_id
            """;

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final Clock clock;

    /** Stats per network id; networks without conversions in the window map to zero stats. */
    @Transactional(readOnly = true)
    public Map<UUID, NetworkStatsDto> statsFor(Collection<UUID> networkIds) {
        Map<UUID, NetworkStatsDto> result = new HashMap<>();
        if (networkIds.isEmpty()) {
            return result;
        }
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("since", Timestamp.from(Instant.now(clock).minus(WINDOW)))
                .addValue("networkIds", networkIds);
        jdbcTemplate.query(SQL, params, rs -> {
            long total = rs.getLong("total");
            long reversed = rs.getLong("reversed");
            result.put(rs.getObject("network_id", UUID.class), new NetworkStatsDto(total, reversed, rate(reversed, total)));
        });
        for (UUID id : networkIds) {
            result.putIfAbsent(id, EMPTY);
        }
        return result;
    }

    static BigDecimal rate(long reversed, long total) {
        if (total == 0) {
            return BigDecimal.ZERO.setScale(RATE_SCALE);
        }
        return BigDecimal.valueOf(reversed).divide(BigDecimal.valueOf(total), RATE_SCALE, RoundingMode.HALF_UP);
    }
}
