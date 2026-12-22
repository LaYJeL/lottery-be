package com.game.lottery.model;

import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.enums.UserLevel;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * A provider-confirmed conversion (spec 5.5). The row holds only the current state; the past lives in
 * {@link ConversionStatusHistory} and the points ledger. Every change of {@code status}, {@code cycle} or
 * {@code reviewRequired} must write a history row in the same transaction.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Entity
@Table(name = "conversions", schema = "lottery")
public class Conversion extends Auditable {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "network_id", nullable = false, updatable = false)
    private AdvertiserNetwork network;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "offer_id", updatable = false)
    private Offer offer;

    @Column(name = "click_id", updatable = false)
    private UUID clickId;

    /** The conversion reference (BitLabs tx / GENERIC txn). */
    @Column(name = "external_txn_id", nullable = false, length = 128, updatable = false)
    private String externalTxnId;

    @Column(name = "external_offer_id", length = 128)
    private String externalOfferId;

    /** GENERIC: offer title snapshot; offerwall networks: {@code null}. */
    @Column(name = "offer_name", length = 255)
    private String offerName;

    @Column(name = "payout_amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal payoutAmount;

    @Column(name = "payout_currency", nullable = false, length = 3)
    private String payoutCurrency;

    @Column(name = "margin_applied", nullable = false, precision = 5, scale = 4)
    private BigDecimal marginApplied;

    /** Total credited to the user, {@link #bonusPoints} included; the ledger posts exactly this amount. */
    @Column(name = "reward_points", nullable = false)
    private long rewardPoints;

    /** Level + streak bonus rate at creation; an admin credit of an UNDER_REVIEW conversion applies it again. */
    @Column(name = "bonus_rate", nullable = false, precision = 5, scale = 4)
    @Builder.Default
    private BigDecimal bonusRate = BigDecimal.ZERO;

    /** The part of {@link #rewardPoints} that comes from the level and streak bonus. */
    @Column(name = "bonus_points", nullable = false)
    @Builder.Default
    private long bonusPoints = 0;

    @Enumerated(EnumType.STRING)
    @Column(name = "level_at_credit", length = 16)
    private UserLevel levelAtCredit;

    @Column(name = "streak_at_credit")
    private Integer streakAtCredit;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private ConversionStatus status;

    @Column(name = "cycle", nullable = false)
    @Builder.Default
    private int cycle = 0;

    @Column(name = "hold_until", nullable = false)
    private Instant holdUntil;

    @Column(name = "approved_at")
    private Instant approvedAt;

    @Column(name = "reversed_at")
    private Instant reversedAt;

    @Column(name = "reversal_reason", length = 255)
    private String reversalReason;

    @Column(name = "clawback_points", nullable = false)
    @Builder.Default
    private long clawbackPoints = 0;

    @Column(name = "debt_points", nullable = false)
    @Builder.Default
    private long debtPoints = 0;

    /** Credited but frozen until an admin acts (never released or changed automatically). */
    @Column(name = "review_required", nullable = false)
    @Builder.Default
    private boolean reviewRequired = false;

    @Column(name = "review_reason", length = 255)
    private String reviewReason;

    @Column(name = "review_dismissed_at")
    private Instant reviewDismissedAt;

    @Column(name = "release_attempts", nullable = false)
    @Builder.Default
    private int releaseAttempts = 0;

    @Column(name = "next_release_attempt_at")
    private Instant nextReleaseAttemptAt;

    @Column(name = "last_release_error", length = 500)
    private String lastReleaseError;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;
}
