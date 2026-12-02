package com.game.lottery.model;

import com.game.lottery.enums.ConversionStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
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
 * Append-only history of conversion status / cycle / review flag changes (spec 5.5). {@code actorId = null} means
 * the system.
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
@Builder
@Immutable
@Entity
@Table(name = "conversion_status_history", schema = "lottery")
public class ConversionStatusHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "conversion_id", nullable = false, updatable = false)
    private UUID conversionId;

    @Enumerated(EnumType.STRING)
    @Column(name = "from_status", length = 16, updatable = false)
    private ConversionStatus fromStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "to_status", nullable = false, length = 16, updatable = false)
    private ConversionStatus toStatus;

    @Column(name = "review_required", nullable = false, updatable = false)
    private boolean reviewRequired;

    @Column(name = "cycle", nullable = false, updatable = false)
    private int cycle;

    @Column(name = "reason", length = 255, updatable = false)
    private String reason;

    @Column(name = "conversion_event_id", updatable = false)
    private UUID conversionEventId;

    @Column(name = "points_transaction_id", updatable = false)
    private UUID pointsTransactionId;

    @Column(name = "actor_id", updatable = false)
    private UUID actorId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    void prePersist() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }
}
