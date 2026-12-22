package com.game.lottery.repository;

import com.game.lottery.enums.VerificationType;
import com.game.lottery.model.VerificationCode;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Verification codes. Rows are never deleted on use or resend: they are the durable send counter of spec 4.8 and are
 * only purged by {@code VerificationCodeCleanupService} after {@code app.phone-verification.code-retention}.
 * {@code created_at} is a legacy {@code TIMESTAMP}; all comparisons use {@link LocalDateTime}.
 */
public interface VerificationCodeRepository extends JpaRepository<VerificationCode, UUID> {

    Optional<VerificationCode> findByUserIdAndType(UUID userId, VerificationType type);

    Optional<VerificationCode> findFirstByUserIdAndTypeOrderByCreatedAtDesc(UUID userId, VerificationType type);

    /** The latest code of the user that was neither used nor superseded. */
    Optional<VerificationCode> findFirstByUserIdAndTypeAndConsumedAtIsNullOrderByCreatedAtDesc(UUID userId,
            VerificationType type);

    /** Supersedes every open code of the user (no delete). */
    @Modifying(flushAutomatically = true)
    @Query("update VerificationCode v set v.consumedAt = :now "
            + "where v.userId = :userId and v.type = :type and v.consumedAt is null")
    int consumeOpenCodes(@Param("userId") UUID userId, @Param("type") VerificationType type,
            @Param("now") Instant now);

    /** Creation times of the user's codes after {@code since}, oldest first (send cap window). */
    @Query("select v.createdAt from VerificationCode v "
            + "where v.userId = :userId and v.type = :type and v.createdAt > :since order by v.createdAt asc")
    List<LocalDateTime> findCreatedAtByUserSince(@Param("userId") UUID userId, @Param("type") VerificationType type,
            @Param("since") LocalDateTime since);

    /** Creation times of codes sent to {@code phoneE164} (any user) after {@code since}, oldest first. */
    @Query("select v.createdAt from VerificationCode v "
            + "where v.phoneE164 = :phoneE164 and v.type = :type and v.createdAt > :since order by v.createdAt asc")
    List<LocalDateTime> findCreatedAtByPhoneSince(@Param("phoneE164") String phoneE164,
            @Param("type") VerificationType type, @Param("since") LocalDateTime since);

    /** Codes sent to anybody after {@code since}. */
    long countByTypeAndCreatedAtAfter(VerificationType type, LocalDateTime since);

    Optional<VerificationCode> findFirstByTypeAndCreatedAtAfterOrderByCreatedAtAsc(VerificationType type,
            LocalDateTime since);

    /** Purges rows created before {@code cutoff}. */
    @Modifying
    @Query("delete from VerificationCode v where v.createdAt < :cutoff")
    int deleteCreatedBefore(@Param("cutoff") LocalDateTime cutoff);
}
