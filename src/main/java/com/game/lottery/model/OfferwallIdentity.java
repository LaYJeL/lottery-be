package com.game.lottery.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.time.Instant;
import java.util.UUID;

/**
 * Pseudonymous per-network user id sent to an offerwall provider instead of the internal user id (spec 5.4, 7.4).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Entity
@Table(name = "offerwall_identities", schema = "lottery")
public class OfferwallIdentity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "network_id", nullable = false, updatable = false)
    private AdvertiserNetwork network;

    /** Random 128-bit value, base62, exactly 22 characters. */
    @Column(name = "external_uid", nullable = false, length = 32, updatable = false)
    private String externalUid;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** Set on anonymisation (P1); callbacks for an unlinked identity resolve to UNKNOWN_USER. */
    @Column(name = "unlinked_at")
    private Instant unlinkedAt;

    @PrePersist
    void prePersist() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }
}
