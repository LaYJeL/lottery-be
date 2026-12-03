package com.game.lottery.service.redemption;

import com.game.lottery.model.RedemptionOption;

import java.math.BigDecimal;

/** Audit snapshot of a redemption option (spec 5.8): the audit log is the option's change history. */
public record RedemptionOptionAuditSnapshot(
        String code,
        String title,
        long pointsCost,
        BigDecimal faceValue,
        String faceCurrency,
        String imageUrl,
        boolean active,
        int sortOrder) {

    public static RedemptionOptionAuditSnapshot of(RedemptionOption option) {
        return new RedemptionOptionAuditSnapshot(option.getCode(), option.getTitle(), option.getPointsCost(),
                option.getFaceValue(), option.getFaceCurrency(), option.getImageUrl(), option.isActive(),
                option.getSortOrder());
    }
}
