package com.game.lottery.dto.admin;

import java.time.Instant;

/**
 * Risk context of a redemption's user (spec 9.2 {@code userStats}): conversion counts by status, balances (debt
 * positive), lifetime credited points ({@code PENDING} + {@code APPROVED}) and points released in the last 7 days.
 */
public record AdminUserStatsDto(
        Instant accountCreatedAt,
        long approvedConversions,
        long reversedConversions,
        long underReviewConversions,
        long pendingPoints,
        long availablePoints,
        long debtPoints,
        long lifetimeCreditedPoints,
        long pointsReleasedLast7Days) {
}
