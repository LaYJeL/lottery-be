package com.game.lottery.dto.admin;

import java.math.BigDecimal;

/**
 * Conversions of a network created in the last 90 days (spec 9.2); {@code reversalRate90d = reversed / count}
 * (scale 4, HALF_UP), 0 when there are none.
 */
public record NetworkStatsDto(long conversions90d, long reversed90d, BigDecimal reversalRate90d) {
}
