package com.game.lottery.mapper;

import com.game.lottery.dto.admin.AdminOfferDto;
import com.game.lottery.dto.offer.OfferDto;
import com.game.lottery.model.Offer;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/** Maps offers for the user and admin APIs (spec 9.2). */
@Mapper(componentModel = "spring")
public interface OfferMapper {

    /** {@code networkCode} is passed in (batch-loaded per page) so the lazy network is never touched per row. */
    @Mapping(target = "networkCode", source = "networkCode")
    OfferDto toDto(Offer offer, String networkCode);

    /** The offer's network must be fetched (entity graph). */
    @Mapping(target = "networkId", source = "offer.network.id")
    @Mapping(target = "networkCode", source = "offer.network.code")
    @Mapping(target = "payoutCurrency", source = "offer.network.payoutCurrency")
    @Mapping(target = "maxRewardPoints", source = "maxRewardPoints")
    AdminOfferDto toAdminDto(Offer offer, long maxRewardPoints);
}
