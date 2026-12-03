package com.game.lottery.service.phone;

import com.game.lottery.config.PhoneVerificationProperties;
import com.game.lottery.repository.VerificationCodeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * Purges verification codes older than {@code app.phone-verification.code-retention} (spec 4.8 step 4, 5.12).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class VerificationCodeCleanupService {

    private final VerificationCodeRepository verificationCodeRepository;
    private final PhoneVerificationProperties properties;

    /** Deletes rows created before {@code now - code-retention}; returns the number of deleted rows. */
    @Transactional
    public int purge(Instant now) {
        // created_at is a legacy TIMESTAMP written in the JVM zone (LocalDateTime), compare in that type
        LocalDateTime cutoff = LocalDateTime.ofInstant(now.minus(properties.getCodeRetention()), ZoneId.systemDefault());
        int deleted = verificationCodeRepository.deleteCreatedBefore(cutoff);
        log.info("Verification code cleanup deleted={}", deleted);
        return deleted;
    }
}
