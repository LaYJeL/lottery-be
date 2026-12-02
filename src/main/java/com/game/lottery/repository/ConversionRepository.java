package com.game.lottery.repository;

import com.game.lottery.model.Conversion;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface ConversionRepository extends JpaRepository<Conversion, UUID> {

    Optional<Conversion> findByNetworkIdAndExternalTxnId(UUID networkId, String externalTxnId);

    boolean existsByNetworkIdAndExternalTxnId(UUID networkId, String externalTxnId);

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
