package com.game.lottery.repository;

import com.game.lottery.model.AdminAuditLog;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.UUID;

public interface AdminAuditLogRepository extends JpaRepository<AdminAuditLog, UUID> {

    /**
     * Audit rows filtered by optional entity type / id, newest first (spec 9.2: fixed order {@code created_at DESC};
     * call with a {@code PageRequest} without a Sort).
     */
    @Query(value = "select l from AdminAuditLog l "
            + "where (:entityType is null or l.entityType = :entityType) "
            + "and (:entityId is null or l.entityId = :entityId) "
            + "order by l.createdAt desc, l.id desc",
            countQuery = "select count(l) from AdminAuditLog l "
                    + "where (:entityType is null or l.entityType = :entityType) "
                    + "and (:entityId is null or l.entityId = :entityId)")
    Page<AdminAuditLog> search(@Param("entityType") String entityType, @Param("entityId") UUID entityId,
            Pageable pageable);
}
