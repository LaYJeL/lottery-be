package com.game.lottery.repository;

import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.model.Conversion;
import jakarta.persistence.LockModeType;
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

    /** Business-row lock (spec 6.5 step 3). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Conversion c where c.id = :id")
    Optional<Conversion> findByIdForUpdate(@Param("id") UUID id);

    /** Business-row lock by conversion reference (resolver, spec 7.6.2 step 1). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Conversion c where c.network.id = :networkId and c.externalTxnId = :externalTxnId")
    Optional<Conversion> findByNetworkIdAndExternalTxnIdForUpdate(@Param("networkId") UUID networkId,
            @Param("externalTxnId") String externalTxnId);
}
