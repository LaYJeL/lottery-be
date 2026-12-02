package com.game.lottery.controller;

import com.game.lottery.dto.admin.AdminOfferDto;
import com.game.lottery.dto.admin.CreateOfferRequest;
import com.game.lottery.dto.admin.UpdateOfferRequest;
import com.game.lottery.service.offer.OfferAdminService;
import com.game.lottery.util.SortWhitelist;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Admin management of direct affiliate offers (spec 9.2). */
@RestController
@RequestMapping("/api/v1/admin/offers")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class AdminOfferController {

    private final OfferAdminService offerAdminService;

    /** Sort whitelist {@code createdAt, sortOrder}; default {@code createdAt,desc}. */
    @GetMapping
    public Page<AdminOfferDto> list(@RequestParam(required = false) UUID networkId, Pageable pageable) {
        SortWhitelist.validate(pageable, OfferAdminService.SORT_WHITELIST);
        return offerAdminService.list(networkId, pageable);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AdminOfferDto create(@Valid @RequestBody CreateOfferRequest request) {
        return offerAdminService.create(request);
    }

    @PutMapping("/{id}")
    public AdminOfferDto update(@PathVariable UUID id, @Valid @RequestBody UpdateOfferRequest request) {
        return offerAdminService.update(id, request);
    }
}
