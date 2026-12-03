package com.game.lottery.repository;

import com.game.lottery.model.UserTaskProgress;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface UserTaskProgressRepository extends JpaRepository<UserTaskProgress, UUID> {
    Optional<UserTaskProgress> findByUserIdAndTaskId(UUID userId, UUID taskId);

    /**
     * Locks only the progress row. Deliberately no {@code join fetch}: a fetch join would make Postgres lock the
     * shared {@code gamification_tasks} row too and serialize every user's claim of the same task. The task is loaded
     * afterwards through the lazy association (plain SELECT, no lock).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from UserTaskProgress p where p.user.id = :userId and p.task.id = :taskId")
    Optional<UserTaskProgress> findByUserIdAndTaskIdForUpdate(@Param("userId") UUID userId,
            @Param("taskId") UUID taskId);
}
