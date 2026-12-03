package com.game.lottery.controller;

import com.game.lottery.dto.admin.AdminNetworkDto;
import com.game.lottery.dto.admin.CreateNetworkRequest;
import com.game.lottery.dto.admin.UpdateNetworkRequest;
import com.game.lottery.service.network.NetworkAdminService;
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

/** Admin management of advertiser networks (spec 9.2). */
@RestController
@RequestMapping("/api/v1/admin/networks")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class AdminNetworkController {

    private final NetworkAdminService networkAdminService;

    /** All networks ordered by code. */
    @GetMapping
    public List<AdminNetworkDto> list() {
        return networkAdminService.list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AdminNetworkDto create(@Valid @RequestBody CreateNetworkRequest request) {
        return networkAdminService.create(request);
    }

    @PutMapping("/{id}")
    public AdminNetworkDto update(@PathVariable UUID id, @Valid @RequestBody UpdateNetworkRequest request) {
        return networkAdminService.update(id, request);
    }
}
