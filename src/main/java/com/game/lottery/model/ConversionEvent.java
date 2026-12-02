package com.game.lottery.model;

import com.game.lottery.enums.ConversionEventKind;
import com.game.lottery.enums.ConversionEventSource;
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

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Durable, append-only provider or admin event of one conversion reference: dedup and ordering source of truth
 * (spec 5.5, 7.6.2). The table rejects UPDATE/DELETE (trigger).
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
@Builder
@Immutable
@Entity
@Table(name = "conversion_events", schema = "lottery")
public class ConversionEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "network_id", nullable = false, updatable = false)
    private UUID networkId;

    /** {@code "<KIND>:<provider tx>"} or {@code "ADMIN:<uuid>"}; unique per network. */
    @Column(name = "provider_event_key", nullable = false, length = 160, updatable = false)
    private String providerEventKey;

    /** = {@code conversions.external_txn_id} this event belongs to. */
    @Column(name = "conversion_ref", nullable = false, length = 128, updatable = false)
    private String conversionRef;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 16, updatable = false)
    private ConversionEventKind kind;

    @Enumerated(EnumType.STRING)
    @Column(name = "source", nullable = false, length = 16, updatable = false)
    private ConversionEventSource source;

    /** As reported (scale 4); {@code null} if the provider sent none. */
    @Column(name = "signed_amount", precision = 19, scale = 4, updatable = false)
    private BigDecimal signedAmount;

    @Column(name = "raw_type", length = 32, updatable = false)
    private String rawType;

    /** Informational, no FK. */
    @Column(name = "postback_event_id", updatable = false)
    private UUID postbackEventId;

    /** Admin for {@code source = ADMIN}. */
    @Column(name = "created_by", updatable = false)
    private UUID createdBy;

    @Column(name = "received_at", nullable = false, updatable = false)
    private Instant receivedAt;

    @PrePersist
    void prePersist() {
        if (receivedAt == null) {
            receivedAt = Instant.now();
        }
    }
}
