package com.game.lottery.dto.admin;

import com.fasterxml.jackson.databind.JsonNode;
import com.game.lottery.enums.AdminAuditAction;

import java.time.Instant;
import java.util.UUID;

/** One admin audit log row (spec 9.2). {@code before}/{@code after} are the stored JSON snapshots. */
public record AdminAuditLogDto(
        UUID id,
        UUID actorId,
        AdminAuditAction action,
        String entityType,
        UUID entityId,
        JsonNode before,
        JsonNode after,
        String reason,
        Instant createdAt) {
}
