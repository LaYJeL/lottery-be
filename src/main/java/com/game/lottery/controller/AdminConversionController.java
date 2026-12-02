package com.game.lottery.controller;

import com.game.lottery.dto.admin.AdminConversionDto;
import com.game.lottery.dto.admin.PostbackEventDto;
import com.game.lottery.dto.admin.ReviewConversionRequest;
import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.enums.PostbackProcessingStatus;
import com.game.lottery.service.conversion.ConversionQueryService;
import com.game.lottery.service.conversion.ConversionReviewService;
import com.game.lottery.util.SortWhitelist;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Admin conversion review queue and raw postback log (spec 8.4, 9.2). */
@RestController
@RequestMapping("/api/v1/admin")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class AdminConversionController {

    private final ConversionQueryService conversionQueryService;
    private final ConversionReviewService conversionReviewService;

    /**
     * Sort whitelist {@code createdAt}; default {@code createdAt,desc}. {@code needsReview=true} ⇒
     * {@code status = UNDER_REVIEW OR review_required}.
     */
    @GetMapping("/conversions")
    public Page<AdminConversionDto> conversions(@RequestParam(required = false) ConversionStatus status,
            @RequestParam(required = false) UUID userId, @RequestParam(required = false) UUID networkId,
            @RequestParam(required = false, defaultValue = "false") boolean needsReview, Pageable pageable) {
        SortWhitelist.validate(pageable, ConversionQueryService.CONVERSION_SORT_WHITELIST);
        return conversionQueryService.searchForAdmin(status, userId, networkId, needsReview, pageable);
    }

    @PutMapping("/conversions/{id}/review")
    public AdminConversionDto review(@PathVariable UUID id, @Valid @RequestBody ReviewConversionRequest request) {
        return conversionReviewService.review(id, request);
    }

    /** Sort whitelist {@code receivedAt}; default {@code receivedAt,desc}. */
    @GetMapping("/postbacks")
    public Page<PostbackEventDto> postbacks(@RequestParam(required = false) PostbackProcessingStatus status,
            @RequestParam(required = false) String networkCode, Pageable pageable) {
        SortWhitelist.validate(pageable, ConversionQueryService.POSTBACK_SORT_WHITELIST);
        return conversionQueryService.searchPostbacks(status, networkCode, pageable);
    }
}
