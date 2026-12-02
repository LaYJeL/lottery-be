package com.game.lottery.service.network;

import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.enums.NetworkPostbackMode;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.model.GenericPostbackConfig;

import java.math.BigDecimal;
import java.util.List;

/**
 * Audit snapshot of a network (spec 5.8). Contains the secret <em>reference</em> only, never a secret.
 */
public record NetworkAuditSnapshot(
        String code,
        String name,
        NetworkAdapterType adapterType,
        String secretRef,
        List<String> allowedIps,
        String payoutCurrency,
        BigDecimal platformMargin,
        int holdDays,
        BigDecimal maxPayoutPerConversion,
        NetworkPostbackMode postbackMode,
        boolean active,
        GenericPostbackConfig postbackConfig) {

    public static NetworkAuditSnapshot of(AdvertiserNetwork network) {
        return new NetworkAuditSnapshot(network.getCode(), network.getName(), network.getAdapterType(),
                network.getSecretRef(), List.copyOf(network.getAllowedIps()), network.getPayoutCurrency(),
                network.getPlatformMargin(), network.getHoldDays(), network.getMaxPayoutPerConversion(),
                network.getPostbackMode(), network.isActive(), network.getPostbackConfig());
    }
}
