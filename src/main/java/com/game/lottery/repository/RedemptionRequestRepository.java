package com.game.lottery.repository;

import com.game.lottery.enums.RedemptionStatus;
import com.game.lottery.model.RedemptionRequest;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface RedemptionRequestRepository extends JpaRepository<RedemptionRequest, UUID> {

    /** Business-row lock (spec 6.5 step 3). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from RedemptionRequest r where r.id = :id")
    Optional<RedemptionRequest> findByIdForUpdate(@Param("id") UUID id);

    boolean existsByUserIdAndStatus(UUID userId, RedemptionStatus status);
}
