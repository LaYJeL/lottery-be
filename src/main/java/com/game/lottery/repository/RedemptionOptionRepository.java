package com.game.lottery.repository;

import com.game.lottery.model.RedemptionOption;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface RedemptionOptionRepository extends JpaRepository<RedemptionOption, UUID> {

    boolean existsByCode(String code);

    /** User list: active options, order {@code sortOrder, pointsCost} (spec 9.2). */
    List<RedemptionOption> findByActiveTrueOrderBySortOrderAscPointsCostAsc();

    /** Admin list: all options in the user order, then by code. */
    List<RedemptionOption> findAllByOrderBySortOrderAscPointsCostAscCodeAsc();
}
