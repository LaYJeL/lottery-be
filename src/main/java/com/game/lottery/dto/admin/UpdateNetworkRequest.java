package com.game.lottery.dto.admin;

import com.game.lottery.enums.NetworkPostbackMode;
import com.game.lottery.model.GenericPostbackConfig;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.List;

/** Updates an advertiser network (spec 9.2): same as create without the immutable {@code code} and {@code adapterType}. */
public record UpdateNetworkRequest(
        @NotBlank String name,
        @NotBlank String secretRef,
        List<String> allowedIps,
        @NotBlank String payoutCurrency,
        @NotNull BigDecimal platformMargin,
        @NotNull Integer holdDays,
        @NotNull BigDecimal maxPayoutPerConversion,
        @NotNull NetworkPostbackMode postbackMode,
        @NotNull Boolean active,
        GenericPostbackConfig postbackConfig) {
}
