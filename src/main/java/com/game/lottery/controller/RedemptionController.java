package com.game.lottery.controller;

import com.game.lottery.dto.redemption.CreateRedemptionRequest;
import com.game.lottery.dto.redemption.RedemptionDto;
import com.game.lottery.dto.redemption.RedemptionEligibilityDto;
import com.game.lottery.dto.redemption.RedemptionOptionDto;
import com.game.lottery.security.CurrentUser;
import com.game.lottery.security.ratelimit.RateLimited;
import com.game.lottery.service.idempotency.IdempotencyService;
import com.game.lottery.service.idempotency.IdempotencyService.IdempotentResponse;
import com.game.lottery.service.redemption.RedemptionEligibilityService;
import com.game.lottery.service.redemption.RedemptionOptionService;
import com.game.lottery.service.redemption.RedemptionService;
import com.game.lottery.util.SortWhitelist;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;
import java.util.UUID;

/** Redemption options, eligibility and the caller's redemptions (spec 8.2, 8.3, 9.2). */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class RedemptionController {

    private final RedemptionService redemptionService;
    private final RedemptionOptionService optionService;
    private final RedemptionEligibilityService eligibilityService;

    /** Active options, order {@code sortOrder, pointsCost}. */
    @RateLimited("read")
    @GetMapping("/redemption-options")
    public List<RedemptionOptionDto> options() {
        return optionService.listActive();
    }

    @RateLimited("read")
    @GetMapping("/redemptions/eligibility")
    public RedemptionEligibilityDto eligibility() {
        return eligibilityService.getEligibility(CurrentUser.get());
    }

    /**
     * Requires {@code X-Idempotency-Key} (validated by the service, 400 {@code IDEMPOTENCY_KEY_REQUIRED}) and a recent
     * login (403 {@code REAUTH_REQUIRED}). 201 + {@code Location}; a replay returns the stored status and
     * {@code Location} with {@code X-Idempotent-Replayed: true}.
     */
    @RateLimited("redemption")
    @PostMapping("/redemptions")
    public ResponseEntity<RedemptionDto> create(@AuthenticationPrincipal Jwt jwt,
            @RequestHeader(value = IdempotencyService.HEADER, required = false) String idempotencyKey,
            @Valid @RequestBody CreateRedemptionRequest request) {
        IdempotentResponse<RedemptionDto> response = redemptionService.create(CurrentUser.get(), jwt, request,
                idempotencyKey);
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(response.status());
        if (response.location() != null) {
            builder.location(URI.create(response.location()));
        }
        if (response.replayed()) {
            builder.header(IdempotencyService.REPLAYED_HEADER, "true");
        }
        return builder.body(response.body());
    }

    /** Sort whitelist {@code createdAt}; default {@code createdAt,desc}. */
    @RateLimited("read")
    @GetMapping("/redemptions")
    public Page<RedemptionDto> list(Pageable pageable) {
        SortWhitelist.validate(pageable, RedemptionService.SORT_WHITELIST);
        return redemptionService.list(CurrentUser.get(), pageable);
    }

    @RateLimited("redemption")
    @PostMapping("/redemptions/{id}/cancel")
    public RedemptionDto cancel(@PathVariable UUID id) {
        return redemptionService.cancel(CurrentUser.get(), id);
    }
}
