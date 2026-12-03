package com.game.lottery.service.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.game.lottery.dto.admin.AdminAuditLogDto;
import com.game.lottery.enums.AdminAuditAction;
import com.game.lottery.exception.InternalInvariantException;
import com.game.lottery.mapper.AdminAuditLogMapper;
import com.game.lottery.model.AdminAuditLog;
import com.game.lottery.repository.AdminAuditLogRepository;
import com.game.lottery.security.CurrentUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/**
 * Writes and reads the append-only admin audit log (spec 4.5, 5.8). {@link #record} always runs inside the admin
 * change's own transaction, so the audit row commits or rolls back together with the change. Snapshots must be
 * dedicated records without voucher codes, secrets or OTPs (never pass entities).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminAuditService {

    private final AdminAuditLogRepository repository;
    private final AdminAuditLogMapper mapper;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /**
     * Records an admin action by the current user ({@link CurrentUser}).
     *
     * @param before snapshot before the change ({@code null} for creations), serialized with the app ObjectMapper
     * @param after  snapshot after the change
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(AdminAuditAction action, String entityType, UUID entityId, Object before, Object after,
            String reason) {
        UUID actorId = CurrentUser.get();
        if (actorId == null) {
            // Programming error: admin changes always run in an authenticated request
            throw new InternalInvariantException("Admin audit requires an authenticated actor");
        }
        AdminAuditLog row = AdminAuditLog.builder()
                .actorId(actorId)
                .action(action)
                .entityType(entityType)
                .entityId(entityId)
                .beforeState(toJson(before))
                .afterState(toJson(after))
                .reason(reason)
                .createdAt(Instant.now(clock))
                .build();
        repository.save(row);
        log.info("Admin audit action={} entityType={} entityId={} actorId={}", action, entityType, entityId, actorId);
    }

    /** Audit rows filtered by optional entity type / id, newest first (fixed order; the client sort is ignored). */
    @Transactional(readOnly = true)
    public Page<AdminAuditLogDto> search(String entityType, UUID entityId, Pageable pageable) {
        Pageable unsorted = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize());
        String type = StringUtils.hasText(entityType) ? entityType.trim() : null;
        return repository.search(type, entityId, unsorted).map(mapper::toDto);
    }

    private JsonNode toJson(Object snapshot) {
        return snapshot == null ? null : objectMapper.valueToTree(snapshot);
    }
}
