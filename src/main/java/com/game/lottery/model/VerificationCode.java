package com.game.lottery.model;

import com.game.lottery.enums.VerificationType;
import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Entity
@Table(name = "verification_codes", schema = "lottery")
public class VerificationCode {

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "code", nullable = false, length = 16)
    private String code;

    @Enumerated(EnumType.STRING)
    @Column(name = "type", nullable = false, length = 32)
    private VerificationType type;

    @Column(name = "expires_at", nullable = false)
    private LocalDateTime expiresAt;

    @Column(name = "attempts", nullable = false)
    @Builder.Default
    private Integer attempts = 0;

    /** Legacy {@code TIMESTAMP} column written from {@code LocalDateTime.now()}; compare in that type (spec 4.8). */
    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    /** Normalized number the code was sent to; confirmation requires the profile phone to still match it. */
    @Column(name = "phone_e164", length = 16)
    private String phoneE164;

    /** Set when the code is used or superseded; rows are kept as the durable send counter (no delete). */
    @Column(name = "consumed_at")
    private Instant consumedAt;

    @PrePersist
    void prePersist() {
        if (id == null) {
            id = UUID.randomUUID();
        }
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
    }
}
