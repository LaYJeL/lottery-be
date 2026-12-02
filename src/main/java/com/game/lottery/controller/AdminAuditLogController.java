package com.game.lottery.controller;

import com.game.lottery.dto.admin.AdminAuditLogDto;
import com.game.lottery.service.audit.AdminAuditService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Read access to the admin audit log (spec 9.2). Fixed order {@code created_at DESC}; {@code sort} is ignored. */
@RestController
@RequestMapping("/api/v1/admin/audit-log")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class AdminAuditLogController {

    private final AdminAuditService adminAuditService;

    @GetMapping
    public Page<AdminAuditLogDto> list(@RequestParam(required = false) String entityType,
            @RequestParam(required = false) UUID entityId, Pageable pageable) {
        return adminAuditService.search(entityType, entityId, pageable);
    }
}
