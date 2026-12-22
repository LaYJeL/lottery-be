package com.game.lottery.repository;

import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.model.Conversion;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

public interface ConversionRepository extends JpaRepository<Conversion, UUID> {

    Optional<Conversion> findByNetworkIdAndExternalTxnId(UUID networkId, String externalTxnId);

    boolean existsByNetworkIdAndExternalTxnId(UUID networkId, String externalTxnId);

    @Query("select c.id from Conversion c where c.network.id = :networkId and c.externalTxnId = :externalTxnId")
    Optional<UUID> findIdByNetworkIdAndExternalTxnId(@Param("networkId") UUID networkId,
            @Param("externalTxnId") String externalTxnId);

    /** Conversions of one click outside the given statuses (GENERIC click cap, spec 7.6.1 step 2.4). */
    long countByClickIdAndStatusNotIn(UUID clickId, Collection<ConversionStatus> statuses);

    /** Conversions of one user for one offer outside the given statuses (GENERIC user cap, spec 7.6.1 step 2.4). */
    @Query("select count(c) from Conversion c where c.userId = :userId and c.offer.id = :offerId"
            + " and c.status not in :statuses")
    long countByUserIdAndOfferIdAndStatusNotIn(@Param("userId") UUID userId, @Param("offerId") UUID offerId,
            @Param("statuses") Collection<ConversionStatus> statuses);

    /**
     * Points the user has earned from conversions that still stand (pending or released, bonus included). Reversed,
     * rejected and not yet reviewed conversions do not count, so the user's level follows reversals by itself.
     */
    @Query("select coalesce(sum(c.rewardPoints), 0) from Conversion c where c.userId = :userId and c.status in ("
            + "com.game.lottery.enums.ConversionStatus.PENDING, com.game.lottery.enums.ConversionStatus.APPROVED)")
    long sumEarnedPoints(@Param("userId") UUID userId);

    /** Business-row lock (spec 6.5 step 3). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Conversion c where c.id = :id")
    Optional<Conversion> findByIdForUpdate(@Param("id") UUID id);

    /** Business-row lock by conversion reference (resolver, spec 7.6.2 step 1). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Conversion c where c.network.id = :networkId and c.externalTxnId = :externalTxnId")
    Optional<Conversion> findByNetworkIdAndExternalTxnIdForUpdate(@Param("networkId") UUID networkId,
            @Param("externalTxnId") String externalTxnId);

    /** The reference of a conversion without loading the entity (advisory lock before the row lock, spec 8.4). */
    @Query("select c.network.id as networkId, c.externalTxnId as externalTxnId from Conversion c where c.id = :id")
    Optional<ConversionReference> findReferenceById(@Param("id") UUID id);

    /** {@code (network_id, external_txn_id)} of one conversion. */
    interface ConversionReference {
        UUID getNetworkId();

        String getExternalTxnId();
    }

    /** The user's conversions with network and offer (spec 9.2, sort whitelist {@code createdAt}). */
    @EntityGraph(attributePaths = { "network", "offer" })
    @Query(value = "select c from Conversion c where c.userId = :userId",
            countQuery = "select count(c) from Conversion c where c.userId = :userId")
    Page<Conversion> findUserConversions(@Param("userId") UUID userId, Pageable pageable);

    /**
     * Admin list with optional filters (spec 9.2). {@code needsReview = true} keeps only conversions with status
     * {@code underReview} (pass {@code UNDER_REVIEW}) or {@code review_required}.
     */
    @EntityGraph(attributePaths = { "network", "offer" })
    @Query(value = "select c from Conversion c where (:status is null or c.status = :status)"
            + " and (:userId is null or c.userId = :userId)"
            + " and (:networkId is null or c.network.id = :networkId)"
            + " and (:needsReview = false or c.status = :underReview or c.reviewRequired = true)",
            countQuery = "select count(c) from Conversion c where (:status is null or c.status = :status)"
                    + " and (:userId is null or c.userId = :userId)"
                    + " and (:networkId is null or c.network.id = :networkId)"
                    + " and (:needsReview = false or c.status = :underReview or c.reviewRequired = true)")
    Page<Conversion> searchForAdmin(@Param("status") ConversionStatus status, @Param("userId") UUID userId,
            @Param("networkId") UUID networkId, @Param("needsReview") boolean needsReview,
            @Param("underReview") ConversionStatus underReview, Pageable pageable);

    /** One conversion with network and offer (admin review response). */
    @EntityGraph(attributePaths = { "network", "offer" })
    @Query("select c from Conversion c where c.id = :id")
    Optional<Conversion> findWithNetworkById(@Param("id") UUID id);
}
