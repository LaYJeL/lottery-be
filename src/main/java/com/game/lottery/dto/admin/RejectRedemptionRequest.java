package com.game.lottery.dto.admin;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Rejects a pending redemption (spec 8.3); the reason is shown to the user. */
public record RejectRedemptionRequest(@NotBlank @Size(max = 500) String reason) {
}
