package com.game.lottery.controller;

import com.game.lottery.dto.admin.AdminRedemptionDto;
import com.game.lottery.dto.admin.ApproveRedemptionRequest;
import com.game.lottery.dto.admin.RejectRedemptionRequest;
import com.game.lottery.enums.RedemptionStatus;
import com.game.lottery.service.redemption.RedemptionAdminService;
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

/** Admin review and fulfilment of redemptions (spec 8.3, 9.2). */
@RestController
@RequestMapping("/api/v1/admin/redemptions")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class AdminRedemptionController {

    private final RedemptionAdminService redemptionAdminService;

    /** Voucher codes masked; sort whitelist {@code createdAt}; default {@code createdAt,asc}. */
    @GetMapping
    public Page<AdminRedemptionDto> list(@RequestParam(required = false) RedemptionStatus status,
            Pageable pageable) {
        SortWhitelist.validate(pageable, RedemptionAdminService.SORT_WHITELIST);
        return redemptionAdminService.list(status, pageable);
    }

    /** Full voucher code (audited as {@code VOUCHER_VIEW} when present). */
    @GetMapping("/{id}")
    public AdminRedemptionDto get(@PathVariable UUID id) {
        return redemptionAdminService.get(id);
    }

    @PutMapping("/{id}/approve")
    public AdminRedemptionDto approve(@PathVariable UUID id, @Valid @RequestBody ApproveRedemptionRequest request) {
        return redemptionAdminService.approve(id, request);
    }

    @PutMapping("/{id}/reject")
    public AdminRedemptionDto reject(@PathVariable UUID id, @Valid @RequestBody RejectRedemptionRequest request) {
        return redemptionAdminService.reject(id, request);
    }
}
