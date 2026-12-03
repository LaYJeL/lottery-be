package com.game.lottery.dto.points;

/** The caller's points balances (spec 9.2); {@code debt} is positive (points owed). */
public record PointsBalanceDto(long pending, long available, long reserved, long debt, long minRedemptionPoints) {
}
