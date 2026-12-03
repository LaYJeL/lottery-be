package com.game.lottery.dto.admin;

import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.enums.NetworkPostbackMode;
import com.game.lottery.model.GenericPostbackConfig;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Admin view of an advertiser network (spec 9.2). Never contains the secret itself, only whether one is configured
 * for {@code secretRef}. {@code postbackUrlExample} is set for GENERIC networks only.
 */
public record AdminNetworkDto(
        UUID id,
        String code,
        String name,
        NetworkAdapterType adapterType,
        String secretRef,
        boolean secretConfigured,
        List<String> allowedIps,
        String payoutCurrency,
        BigDecimal platformMargin,
        int holdDays,
        BigDecimal maxPayoutPerConversion,
        NetworkPostbackMode postbackMode,
        boolean active,
        GenericPostbackConfig postbackConfig,
        String postbackUrl,
        String postbackUrlExample,
        NetworkStatsDto stats,
        Instant createdAt,
        Instant modifiedAt) {
}
