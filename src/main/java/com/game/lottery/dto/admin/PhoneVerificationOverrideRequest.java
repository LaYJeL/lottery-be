package com.game.lottery.dto.admin;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Admin phone verification override (spec 4.8 step 6, 9.2). */
public record PhoneVerificationOverrideRequest(
        @NotNull Boolean verified,
        @NotBlank @Size(max = 500) String reason) {
}
