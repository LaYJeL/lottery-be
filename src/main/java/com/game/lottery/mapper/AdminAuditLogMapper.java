package com.game.lottery.mapper;

import com.game.lottery.dto.admin.AdminAuditLogDto;
import com.game.lottery.model.AdminAuditLog;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(componentModel = "spring")
public interface AdminAuditLogMapper {

    @Mapping(target = "before", source = "beforeState")
    @Mapping(target = "after", source = "afterState")
    AdminAuditLogDto toDto(AdminAuditLog log);
}
