package com.game.lottery.repository;

import com.game.lottery.model.AdvertiserNetwork;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AdvertiserNetworkRepository extends JpaRepository<AdvertiserNetwork, UUID> {

    Optional<AdvertiserNetwork> findByCode(String code);

    boolean existsByCode(String code);

    boolean existsBySecretRef(String secretRef);

    boolean existsBySecretRefAndIdNot(String secretRef, UUID id);

    List<AdvertiserNetwork> findAllByOrderByCodeAsc();

    /** Union source for {@code PostbackSourceAllowlist} (all networks, regardless of mode/active). */
    @Query(value = "SELECT DISTINCT unnest(allowed_ips) FROM lottery.advertiser_networks", nativeQuery = true)
    List<String> findAllAllowedIps();
}
