package com.game.lottery.controller;

import com.game.lottery.dto.points.LedgerEntryDto;
import com.game.lottery.dto.points.PointsBalanceDto;
import com.game.lottery.security.CurrentUser;
import com.game.lottery.security.ratelimit.RateLimited;
import com.game.lottery.service.ledger.PointsQueryService;
import com.game.lottery.util.SortWhitelist;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Set;

/** The caller's points balance and ledger history (spec 9.2). */
@RestController
@RequestMapping("/api/v1/points")
@RequiredArgsConstructor
public class PointsController {

    private static final Set<String> LEDGER_SORT_WHITELIST = Set.of(PointsQueryService.LEDGER_SORT_PROPERTY);

    private final PointsQueryService pointsQueryService;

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
}
