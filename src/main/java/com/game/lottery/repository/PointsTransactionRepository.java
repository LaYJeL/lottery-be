package com.game.lottery.repository;

import com.game.lottery.enums.LedgerReferenceType;
import com.game.lottery.model.PointsTransaction;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Read-only access; transactions are written by {@code LedgerService} via JDBC only. */
public interface PointsTransactionRepository extends JpaRepository<PointsTransaction, UUID> {

    Optional<PointsTransaction> findByIdempotencyKey(String idempotencyKey);

    List<PointsTransaction> findByReferenceTypeAndReferenceIdOrderByCreatedAtAsc(LedgerReferenceType referenceType,
            UUID referenceId);
}
