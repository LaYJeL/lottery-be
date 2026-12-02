package com.game.lottery.mapper;

import com.game.lottery.dto.admin.AdminRedemptionOptionDto;
import com.game.lottery.dto.redemption.RedemptionOptionDto;
import com.game.lottery.model.RedemptionOption;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

import java.math.BigDecimal;

/** Maps redemption options for the user and admin APIs (spec 9.2). */
@Mapper(componentModel = "spring")
public interface RedemptionOptionMapper {

    RedemptionOptionDto toDto(RedemptionOption option);

    /** {@code minPointsCost} and {@code impliedPointsPerUnit} are computed by {@code RedemptionOptionService}. */
    @Mapping(target = "minPointsCost", source = "minPointsCost")
    @Mapping(target = "impliedPointsPerUnit", source = "impliedPointsPerUnit")
    AdminRedemptionOptionDto toAdminDto(RedemptionOption option, long minPointsCost, BigDecimal impliedPointsPerUnit);
}
