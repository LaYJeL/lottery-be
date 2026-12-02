package com.game.lottery.repository;

import com.game.lottery.model.PointsAccount;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

/**
 * Read-only access to points accounts; rows and balances are written by {@code PointsAccountService} /
 * {@code LedgerService} via JDBC only (spec 6.1).
 */
public interface PointsAccountRepository extends JpaRepository<PointsAccount, UUID> {

    List<PointsAccount> findByUserId(UUID userId);
}
