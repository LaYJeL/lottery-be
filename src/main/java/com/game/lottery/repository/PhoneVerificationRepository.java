package com.game.lottery.repository;

import com.game.lottery.model.PhoneVerification;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface PhoneVerificationRepository extends JpaRepository<PhoneVerification, UUID> {

    /** The active binding of a number (at most one, partial unique index). */
    Optional<PhoneVerification> findByPhoneE164AndReleasedAtIsNull(String phoneE164);
}
