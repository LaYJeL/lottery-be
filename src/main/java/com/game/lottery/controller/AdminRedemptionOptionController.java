package com.game.lottery.controller;

import com.game.lottery.dto.admin.AdminRedemptionOptionDto;
import com.game.lottery.dto.admin.UpsertRedemptionOptionRequest;
import com.game.lottery.service.redemption.RedemptionOptionService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Admin management and pricing of redemption options (spec 9.2). */
@RestController
@RequestMapping("/api/v1/admin/redemption-options")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class AdminRedemptionOptionController {

    private final RedemptionOptionService optionService;

    @GetMapping
    public List<AdminRedemptionOptionDto> list() {
        return optionService.listAll();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AdminRedemptionOptionDto create(@Valid @RequestBody UpsertRedemptionOptionRequest request) {
        return optionService.create(request);
    }

    /** {@code code} is immutable and must equal the stored code. */
    @PutMapping("/{id}")
    public AdminRedemptionOptionDto update(@PathVariable UUID id,
            @Valid @RequestBody UpsertRedemptionOptionRequest request) {
        return optionService.update(id, request);
    }
}
