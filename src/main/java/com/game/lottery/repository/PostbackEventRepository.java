package com.game.lottery.repository;

import com.game.lottery.enums.PostbackProcessingStatus;
import com.game.lottery.model.PostbackEvent;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.UUID;

public interface PostbackEventRepository extends JpaRepository<PostbackEvent, UUID> {

    /** Admin raw-log list with optional filters, network fetched (spec 9.2, sort whitelist {@code receivedAt}). */
    @EntityGraph(attributePaths = "network")
    @Query(value = "select p from PostbackEvent p where (:status is null or p.processingStatus = :status)"
            + " and (:networkCode is null or p.network.code = :networkCode)",
            countQuery = "select count(p) from PostbackEvent p where (:status is null or p.processingStatus = :status)"
                    + " and (:networkCode is null or p.network.code = :networkCode)")
    Page<PostbackEvent> search(@Param("status") PostbackProcessingStatus status,
            @Param("networkCode") String networkCode, Pageable pageable);
}
