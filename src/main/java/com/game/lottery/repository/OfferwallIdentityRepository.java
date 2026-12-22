package com.game.lottery.repository;

import com.game.lottery.model.OfferwallIdentity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface OfferwallIdentityRepository extends JpaRepository<OfferwallIdentity, UUID> {

    Optional<OfferwallIdentity> findByUserIdAndNetworkId(UUID userId, UUID networkId);

    /** Resolves a provider callback's uid to a still linked identity. */
    Optional<OfferwallIdentity> findByNetworkIdAndExternalUidAndUnlinkedAtIsNull(UUID networkId, String externalUid);

    /** Whether the user has ever opened an offerwall (the identity is created with the first offerwall URL). */
    boolean existsByUserId(UUID userId);
}
