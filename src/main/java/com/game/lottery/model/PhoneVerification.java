package com.game.lottery.model;

import com.game.lottery.enums.PhoneVerificationMethod;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/**
 * Binding of an E.164 phone number to the account that verified it (spec 4.8). At most one active
 * ({@code releasedAt == null}) binding per number (partial unique index); only an admin releases a binding.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Entity
@Table(name = "phone_verifications", schema = "lottery")
public class PhoneVerification {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "phone_e164", nullable = false, length = 16, updatable = false)
    private String phoneE164;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(name = "method", nullable = false, length = 16, updatable = false)
    private PhoneVerificationMethod method;

    @Column(name = "verified_at", nullable = false, updatable = false)
    private Instant verifiedAt;

    /** Admin for {@code method = ADMIN}. */
    @Column(name = "verified_by", updatable = false)
    private UUID verifiedBy;

    @Column(name = "released_at")
    private Instant releasedAt;

    @Column(name = "released_by")
    private UUID releasedBy;
}
