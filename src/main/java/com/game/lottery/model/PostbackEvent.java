package com.game.lottery.model;

import com.game.lottery.enums.PostbackEventKind;
import com.game.lottery.enums.PostbackProcessingStatus;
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
 * Raw diagnostic log of one postback request (spec 5.5, 7.6 step 7). Not used for dedup; may be purged (5.12).
 * {@code rawQuery} is always redacted and truncated before it is stored.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Entity
@Table(name = "postback_events", schema = "lottery")
public class PostbackEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "network_id", nullable = false, updatable = false)
    private AdvertiserNetwork network;

    @Column(name = "received_at", nullable = false, updatable = false)
    private Instant receivedAt;

    @Column(name = "remote_ip", nullable = false, length = 45, updatable = false)
    private String remoteIp;

    @Column(name = "http_method", nullable = false, length = 8, updatable = false)
    private String httpMethod;

    @Column(name = "raw_query", length = 2048, updatable = false)
    private String rawQuery;

    @Column(name = "sampled", nullable = false, updatable = false)
    private boolean sampled;

    @Column(name = "user_agent", length = 512, updatable = false)
    private String userAgent;

    @Column(name = "signature_valid")
    private Boolean signatureValid;

    @Column(name = "ip_allowed")
    private Boolean ipAllowed;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_kind", length = 16)
    private PostbackEventKind eventKind;

    @Column(name = "provider_event_key", length = 160)
    private String providerEventKey;

    @Column(name = "conversion_ref", length = 128)
    private String conversionRef;

    @Enumerated(EnumType.STRING)
    @Column(name = "processing_status", nullable = false, length = 32)
    private PostbackProcessingStatus processingStatus;

    @Column(name = "error_message", length = 1000)
    private String errorMessage;

    /** Informational, no FK (the raw log is purged independently). */
    @Column(name = "conversion_id")
    private UUID conversionId;

    @Column(name = "processed_at")
    private Instant processedAt;

    @PrePersist
    void prePersist() {
        if (receivedAt == null) {
            receivedAt = Instant.now();
        }
    }
}
