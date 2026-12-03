package com.game.lottery.mapper;

import com.game.lottery.dto.admin.AdminRedemptionDto;
import com.game.lottery.dto.admin.AdminUserStatsDto;
import com.game.lottery.dto.redemption.RedemptionDto;
import com.game.lottery.enums.RedemptionStatus;
import com.game.lottery.model.RedemptionRequest;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/**
 * Maps redemption requests for the user and admin APIs (spec 9.2). The option must be loaded (fetch join or inside
 * the transaction). The user DTO shows the voucher code and fulfilment reference only for {@code APPROVED} and the
 * rejection reason only for {@code REJECTED}.
 */
@Mapper(componentModel = "spring", imports = RedemptionStatus.class)
public interface RedemptionMapper {

    @Mapping(target = "optionId", source = "option.id")
    @Mapping(target = "optionCode", source = "option.code")
    @Mapping(target = "optionTitle", source = "option.title")
    @Mapping(target = "voucherCode", expression = "java(redemption.getStatus() == RedemptionStatus.APPROVED"
            + " ? redemption.getVoucherCode() : null)")
    @Mapping(target = "fulfillmentReference", expression = "java(redemption.getStatus() == RedemptionStatus.APPROVED"
            + " ? redemption.getFulfillmentReference() : null)")
    @Mapping(target = "rejectionReason", expression = "java(redemption.getStatus() == RedemptionStatus.REJECTED"
            + " ? redemption.getRejectionReason() : null)")
    RedemptionDto toDto(RedemptionRequest redemption);

    /**
     * @param voucher       the voucher code to show: masked for lists, full for the audited detail view
     * @param userEmail     batch-loaded user e-mail
     * @param userPhone     batch-loaded user phone
     * @param phoneVerified batch-loaded phone verification flag
     * @param userStats     batch-loaded risk context
     */
    @Mapping(target = "id", source = "redemption.id")
    @Mapping(target = "optionId", source = "redemption.option.id")
    @Mapping(target = "optionCode", source = "redemption.option.code")
    @Mapping(target = "optionTitle", source = "redemption.option.title")
    @Mapping(target = "pointsCost", source = "redemption.pointsCost")
    @Mapping(target = "faceValue", source = "redemption.faceValue")
    @Mapping(target = "faceCurrency", source = "redemption.faceCurrency")
    @Mapping(target = "status", source = "redemption.status")
    @Mapping(target = "voucherCode", source = "voucher")
    @Mapping(target = "fulfillmentReference", source = "redemption.fulfillmentReference")
    @Mapping(target = "rejectionReason", source = "redemption.rejectionReason")
    @Mapping(target = "createdAt", source = "redemption.createdAt")
    @Mapping(target = "decidedAt", source = "redemption.decidedAt")
    @Mapping(target = "userId", source = "redemption.userId")
    @Mapping(target = "userEmail", source = "userEmail")
    @Mapping(target = "userPhone", source = "userPhone")
    @Mapping(target = "phoneVerified", source = "phoneVerified")
    @Mapping(target = "adminNote", source = "redemption.adminNote")
    @Mapping(target = "decidedBy", source = "redemption.decidedBy")
    @Mapping(target = "userStats", source = "userStats")
    AdminRedemptionDto toAdminDto(RedemptionRequest redemption, String voucher, String userEmail, String userPhone,
            boolean phoneVerified, AdminUserStatsDto userStats);
}
