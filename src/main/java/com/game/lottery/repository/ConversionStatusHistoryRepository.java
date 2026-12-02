package com.game.lottery.repository;

import com.game.lottery.model.ConversionStatusHistory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ConversionStatusHistoryRepository extends JpaRepository<ConversionStatusHistory, UUID> {

    List<ConversionStatusHistory> findByConversionIdOrderByCreatedAtAscIdAsc(UUID conversionId);
}
