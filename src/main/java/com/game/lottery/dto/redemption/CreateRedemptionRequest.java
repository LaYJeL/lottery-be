package com.game.lottery.dto.redemption;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/** Body of {@code POST /api/v1/redemptions} (spec 9.2). */
public record CreateRedemptionRequest(@NotNull UUID optionId) {
}
