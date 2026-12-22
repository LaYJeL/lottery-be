package com.game.lottery.repository;

import com.game.lottery.model.Click;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface ClickRepository extends JpaRepository<Click, UUID> {

    /** {@code SELECT ... FOR UPDATE} on the click row (GENERIC credit, spec 6.5 step 2). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Click c where c.clickId = :clickId")
    Optional<Click> findByIdForUpdate(@Param("clickId") UUID clickId);

    boolean existsByUserId(UUID userId);
}
