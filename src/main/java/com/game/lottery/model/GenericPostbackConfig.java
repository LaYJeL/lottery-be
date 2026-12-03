package com.game.lottery.model;

import com.game.lottery.enums.GenericSignatureMode;

import java.util.List;

/**
 * Postback parameter mapping of a GENERIC network, stored as JSONB in {@code advertiser_networks.postback_config}
 * (spec 5.4). Required: {@code clickIdParam}, {@code txnIdParam}, {@code signatureMode}, {@code signatureParam}.
 * A {@code null} {@code statusParam} makes every postback an approval; status matching is case-insensitive.
 * {@code redactParams} values are replaced by {@code ***} before the raw query is stored or logged.
 */
public record GenericPostbackConfig(
        String clickIdParam,
        String txnIdParam,
        String payoutParam,
        String currencyParam,
        String statusParam,
        List<String> approvedValues,
        List<String> pendingValues,
        List<String> reversedValues,
        GenericSignatureMode signatureMode,
        String signatureParam,
        List<String> redactParams) {
}
