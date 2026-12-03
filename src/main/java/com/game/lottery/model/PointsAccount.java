package com.game.lottery.model;

import com.game.lottery.enums.PointsAccountType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

import java.time.Instant;
import java.util.UUID;

/**
 * A points ledger account (spec 6.1). Read model only: rows are created by a native upsert in
 * {@code PointsAccountService} and balances are changed exclusively by {@code LedgerService} through JDBC under a
 * row lock, so a stale managed entity can never be written back. {@code userId} is {@code null} for system accounts,
 * whose {@code balance} column always stays 0 (their real balance is the sum of their entries).
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
@Builder
@Immutable
@Entity
@Table(name = "points_accounts", schema = "lottery")
public class PointsAccount {

    @Id
    private UUID id;

    @Column(name = "user_id", updatable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(name = "type", nullable = false, length = 32, updatable = false)
    private PointsAccountType type;

    @Column(name = "balance", nullable = false)
    private long balance;

    @Column(name = "version", nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "modified_at", nullable = false)
    private Instant modifiedAt;
}
