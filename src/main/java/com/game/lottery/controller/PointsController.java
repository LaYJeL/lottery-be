package com.game.lottery.controller;

import com.game.lottery.dto.points.ConversionDto;
import com.game.lottery.dto.points.LedgerEntryDto;
import com.game.lottery.dto.points.PointsBalanceDto;
import com.game.lottery.security.CurrentUser;
import com.game.lottery.security.ratelimit.RateLimited;
import com.game.lottery.service.conversion.ConversionQueryService;
import com.game.lottery.service.ledger.PointsQueryService;
import com.game.lottery.util.SortWhitelist;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Set;

/** The caller's points balance, ledger history and conversions (spec 9.2). */
@RestController
@RequestMapping("/api/v1/points")
@RequiredArgsConstructor
public class PointsController {

    private static final Set<String> LEDGER_SORT_WHITELIST = Set.of(PointsQueryService.LEDGER_SORT_PROPERTY);

    private final PointsQueryService pointsQueryService;
    private final ConversionQueryService conversionQueryService;

    @RateLimited("read")
    @GetMapping("/balance")
    public PointsBalanceDto balance() {
        return pointsQueryService.getBalance(CurrentUser.get());
    }

    /** Sort whitelist {@code createdAt}; default {@code createdAt,desc}. */
    @RateLimited("read")
    @GetMapping("/ledger")
    public Page<LedgerEntryDto> ledger(Pageable pageable) {
        SortWhitelist.validate(pageable, LEDGER_SORT_WHITELIST);
        return pointsQueryService.getLedger(CurrentUser.get(), pageable);
    }

    /** The caller's conversions; sort whitelist {@code createdAt}; default {@code createdAt,desc}. */
    @RateLimited("read")
    @GetMapping("/conversions")
    public Page<ConversionDto> conversions(Pageable pageable) {
        SortWhitelist.validate(pageable, ConversionQueryService.CONVERSION_SORT_WHITELIST);
        return conversionQueryService.getUserConversions(CurrentUser.get(), pageable);
    }
}
