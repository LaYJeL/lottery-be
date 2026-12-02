package com.game.lottery.dto.admin;

import com.game.lottery.enums.ConversionReviewAction;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Admin decision on a conversion in review (spec 8.4). */
public record ReviewConversionRequest(
        @NotNull ConversionReviewAction action,
        @NotBlank @Size(max = 500) String note) {
}
