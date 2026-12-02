package com.game.lottery.mapper;

import com.game.lottery.dto.admin.AdminNetworkDto;
import com.game.lottery.dto.admin.NetworkStatsDto;
import com.game.lottery.model.AdvertiserNetwork;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/** Maps advertiser networks for the admin API (spec 9.2); the derived fields are computed by the service. */
@Mapper(componentModel = "spring")
public interface NetworkMapper {

    @Mapping(target = "id", source = "network.id")
    @Mapping(target = "createdAt", source = "network.createdAt")
    @Mapping(target = "modifiedAt", source = "network.modifiedAt")
    @Mapping(target = "secretConfigured", source = "secretConfigured")
    @Mapping(target = "postbackUrl", source = "postbackUrl")
    @Mapping(target = "postbackUrlExample", source = "postbackUrlExample")
    @Mapping(target = "stats", source = "stats")
    AdminNetworkDto toDto(AdvertiserNetwork network, NetworkStatsDto stats, boolean secretConfigured,
            String postbackUrl, String postbackUrlExample);
}
