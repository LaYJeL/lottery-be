package com.game.lottery.dto.admin;

import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.enums.NetworkPostbackMode;
import com.game.lottery.model.GenericPostbackConfig;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.List;

/**
 * Creates an advertiser network (spec 9.2). Cross-field and business rules (code format, margin/hold bounds, literal
 * IPs, GENERIC config) are validated by {@code NetworkAdminService} (400 {@code VALIDATION_FAILED}).
 */
public record CreateNetworkRequest(
        @NotBlank String code,
        @NotBlank String name,
        @NotNull NetworkAdapterType adapterType,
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
