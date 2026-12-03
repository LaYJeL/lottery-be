package com.game.lottery.repository;

import com.game.lottery.model.PointsLedgerEntry;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

/** Read-only access; entries are written by {@code LedgerService} via JDBC only. */
public interface PointsLedgerEntryRepository extends JpaRepository<PointsLedgerEntry, UUID> {

    /**
     * Entries on the user's own accounts with their transaction and account (spec 6.7). Sort whitelist:
     * {@code createdAt} (validated by the controller).
     */
    @Query(value = "select e from PointsLedgerEntry e join fetch e.transaction t join fetch e.account a "
            + "where a.userId = :userId",
            countQuery = "select count(e) from PointsLedgerEntry e join e.account a where a.userId = :userId")
    Page<PointsLedgerEntry> findUserEntries(@Param("userId") UUID userId, Pageable pageable);

    @Query("select e from PointsLedgerEntry e join fetch e.account a where e.transaction.id = :transactionId")
    List<PointsLedgerEntry> findByTransactionId(@Param("transactionId") UUID transactionId);
}
