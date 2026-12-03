package com.game.lottery.repository;

import com.game.lottery.model.IdempotencyKey;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKey, UUID> {

    Optional<IdempotencyKey> findByUserIdAndScopeAndIdemKey(UUID userId, String scope, String idemKey);
}
