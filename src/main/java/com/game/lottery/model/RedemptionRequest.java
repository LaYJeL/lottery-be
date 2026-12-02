package com.game.lottery.model;

import com.game.lottery.enums.RedemptionStatus;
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
 * A user's manual redemption request (spec 5.6, 8). Price fields are snapshots of the option at creation time.
 * {@code voucherCode} is sensitive: never logged, masked in admin lists.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Entity
@Table(name = "redemption_requests", schema = "lottery")
public class RedemptionRequest extends Auditable {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "option_id", nullable = false, updatable = false)
    private RedemptionOption option;

    @Column(name = "points_cost", nullable = false, updatable = false)
    private long pointsCost;

    @Column(name = "face_value", nullable = false, precision = 19, scale = 2, updatable = false)
    private BigDecimal faceValue;

    @Column(name = "face_currency", nullable = false, length = 3, updatable = false)
    private String faceCurrency;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private RedemptionStatus status;

    @ToString.Exclude
    @Column(name = "voucher_code", length = 512)
    private String voucherCode;

    @Column(name = "fulfillment_reference", length = 255)
    private String fulfillmentReference;

    @Column(name = "rejection_reason", length = 500)
    private String rejectionReason;

    @Column(name = "admin_note", length = 1000)
    private String adminNote;

    @Column(name = "decided_by")
    private UUID decidedBy;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "reserve_txn_id")
    private UUID reserveTxnId;

    @Column(name = "settle_txn_id")
    private UUID settleTxnId;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;
}
