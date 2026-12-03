package com.game.lottery.mapper;

import com.game.lottery.dto.admin.PostbackEventDto;
import com.game.lottery.model.PostbackEvent;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/** Maps raw postback log rows for the admin API (spec 9.2). The network must be fetched. */
@Mapper(componentModel = "spring")
public interface PostbackEventMapper {

    @Mapping(target = "networkCode", source = "network.code")
    PostbackEventDto toDto(PostbackEvent event);
}
