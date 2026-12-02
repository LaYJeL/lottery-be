package com.game.lottery.repository;

import com.game.lottery.model.RedemptionOption;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface RedemptionOptionRepository extends JpaRepository<RedemptionOption, UUID> {

    boolean existsByCode(String code);

    List<RedemptionOption> findByActiveTrueOrderBySortOrderAscPointsCostAsc();
}
