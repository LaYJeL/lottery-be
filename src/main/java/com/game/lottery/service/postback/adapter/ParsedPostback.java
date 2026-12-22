package com.game.lottery.service.postback.adapter;

import com.game.lottery.enums.PostbackEventKind;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Provider-independent content of a verified postback (spec 7.2).
 *
 * @param kind                 CREDIT | REVERSAL | REINSTATEMENT | IGNORE | NEEDS_REVIEW
 * @param providerEventKey     {@code "<KIND>:<provider tx>"}; unique per network per distinct provider event
 * @param conversionRef        CREDIT: the new conversion's key; REVERSAL/REINSTATEMENT: key of the original;
 *                             {@code null} for IGNORE / NEEDS_REVIEW
 * @param userRef              offerwall networks: external uid; GENERIC: {@code null}
 * @param clickId              GENERIC: click id ({@code null} if missing or unparsable); others: {@code null}
 * @param payoutAmount         signed as received, scale 4 ({@code HALF_UP}); {@code null} if absent
 * @param payoutCurrency       {@code null} = the network's payout currency
 * @param networkRewardValue   provider's user-currency value (BITLABS {@code val}, CPX_RESEARCH
 *                             {@code amount_local}), informational
 * @param recommendedHoldDays  BITLABS {@code delay}, {@code null} if absent
 * @param externalOfferId      provider offer id, if sent
 * @param rawType              provider type/status value, at most 32 characters
 * @param reason               set when kind is IGNORE or NEEDS_REVIEW
 */
public record ParsedPostback(
        PostbackEventKind kind,
        String providerEventKey,
        String conversionRef,
        String userRef,
        UUID clickId,
        BigDecimal payoutAmount,
        String payoutCurrency,
        BigDecimal networkRewardValue,
        Integer recommendedHoldDays,
        String externalOfferId,
        String rawType,
        String reason) {
}
