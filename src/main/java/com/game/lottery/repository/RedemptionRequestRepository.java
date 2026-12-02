package com.game.lottery.repository;

import com.game.lottery.enums.RedemptionStatus;
import com.game.lottery.model.RedemptionRequest;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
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

    /** The user's redemptions with their option (spec 9.2, sort whitelist {@code createdAt}). */
    @EntityGraph(attributePaths = "option")
    @Query(value = "select r from RedemptionRequest r where r.userId = :userId",
            countQuery = "select count(r) from RedemptionRequest r where r.userId = :userId")
    Page<RedemptionRequest> findUserRedemptions(@Param("userId") UUID userId, Pageable pageable);

    /** Admin list with an optional status filter, option fetched (spec 9.2, sort whitelist {@code createdAt}). */
    @EntityGraph(attributePaths = "option")
    @Query(value = "select r from RedemptionRequest r where (:status is null or r.status = :status)",
            countQuery = "select count(r) from RedemptionRequest r where (:status is null or r.status = :status)")
    Page<RedemptionRequest> searchForAdmin(@Param("status") RedemptionStatus status, Pageable pageable);

    /** One redemption with its option. */
    @EntityGraph(attributePaths = "option")
    @Query("select r from RedemptionRequest r where r.id = :id")
    Optional<RedemptionRequest> findWithOptionById(@Param("id") UUID id);
}
