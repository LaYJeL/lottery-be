package com.game.lottery.mapper;

import com.game.lottery.dto.admin.AdminConversionDto;
import com.game.lottery.dto.points.ConversionDto;
import com.game.lottery.enums.ConversionStatus;
import com.game.lottery.model.Conversion;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/** Maps conversions for the user and admin APIs (spec 9.2). The network (and offer) must be fetched. */
@Mapper(componentModel = "spring", imports = ConversionStatus.class)
public interface ConversionMapper {

    @Mapping(target = "networkCode", source = "network.code")
    @Mapping(target = "networkName", source = "network.name")
    @Mapping(target = "offerTitle", expression = "java(conversion.getOffer() != null"
            + " ? conversion.getOffer().getTitle() : conversion.getOfferName())")
    @Mapping(target = "underReview", expression = "java(conversion.getStatus() == ConversionStatus.UNDER_REVIEW"
            + " || conversion.isReviewRequired())")
    ConversionDto toDto(Conversion conversion);

    @Mapping(target = "networkCode", source = "network.code")
    @Mapping(target = "offerId", source = "offer.id")
    AdminConversionDto toAdminDto(Conversion conversion);
}
