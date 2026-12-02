package com.game.lottery.repository;

import com.game.lottery.model.ConversionEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ConversionEventRepository extends JpaRepository<ConversionEvent, UUID> {

    boolean existsByNetworkIdAndProviderEventKey(UUID networkId, String providerEventKey);

    /** Dedup lookup (spec 7.6.1 step 1). */
    Optional<ConversionEvent> findByNetworkIdAndProviderEventKey(UUID networkId, String providerEventKey);

    /** All events of one conversion reference in processing order (spec 7.6.2 step 2). */
    List<ConversionEvent> findByNetworkIdAndConversionRefOrderByReceivedAtAscIdAsc(UUID networkId,
            String conversionRef);
}
